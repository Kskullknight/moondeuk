package kr.moondeuk.api.review.generation.application;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.credit.application.CreditPricing;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.FolderPlan;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.FolderNameOrigin;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    // 사진 임시 이름의 날짜는 사용자 체감 기준 — 서버 UTC가 아니라 KST 로 짓는다.
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final ContentRepository contentRepository;
    private final QuizGenerationJobRepository jobRepository;
    private final QuizGenerationService generationService;
    private final FolderNamingPolicy namingPolicy;
    private final GenerationBillingService generationBillingService;
    private final CreditPricing pricing;
    private final LlmInputTokenPolicy tokenPolicy;
    private final FairUsePolicy fairUsePolicy;
    private final PostHogAnalytics analytics;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    // 생성 잡을 지켜보는 확장점(리그 v3) — 리그 문제집이 될 잡을 진행 중 중복 판정에서 빼는 데 쓴다
    private final List<QuizGenerationHook> hooks;

    // 이미 업로드된 file(콘텐츠)들로부터 폴더 단위로 퀴즈 생성을 시작한다.
    // 검증은 원자적 — 전 폴더의 전 파일을 먼저 확인하고, 하나라도 실패하면 잡을 전혀 만들지 않는다.
    // 트랜잭션을 걸지 않아 각 save가 즉시 커밋되고, 그 뒤에 비동기를 발사해도 잡 조회 레이스가 없다.
    public List<StartedJob> startGeneration(String memberId, List<FolderPlan> folders) {
        return startGeneration(memberId, folders, true, started -> {
        });
    }

    // beforeDispatch: 잡 저장 뒤·비동기 발사 전에 부른다 — 생성 결과를 받을 쪽(리그 v3 사용자 리그)이 잡 ID 로 자기 기록을
    // 먼저 남겨 두게 한다(발사 뒤면 빠른 잡이 기록보다 먼저 끝날 수 있다). 여기서 예외가 나면 잡을 발사하지 않고
    // 실패로 닫아 선차감 크레딧을 전액 환불한 뒤 예외를 그대로 던진다.
    // 이 경로는 진행 중 중복 판정을 하지 않는다 — 호출부(리그)는 자기 잡 ID 로 기록을 남겨야 해서 기존 잡을 받을 수 없다.
    public List<StartedJob> startGeneration(String memberId, List<FolderPlan> folders,
                                            Consumer<List<StartedJob>> beforeDispatch) {
        return startGeneration(memberId, folders, false, beforeDispatch);
    }

    private List<StartedJob> startGeneration(String memberId, List<FolderPlan> folders, boolean reuseUnfinished,
                                             Consumer<List<StartedJob>> beforeDispatch) {
        if (folders == null || folders.isEmpty()) {
            throw new IllegalArgumentException("folders는 비어 있을 수 없습니다.");
        }
        for (FolderPlan folder : folders) {
            if (folder.fileIds() == null || folder.fileIds().isEmpty()) {
                throw new IllegalArgumentException("폴더의 fileIds는 비어 있을 수 없습니다.");
            }
        }
        // 검증은 원자적 — 전 폴더의 전 파일을 먼저 확인하고, 하나라도 실패하면 잡을 전혀 만들지 않는다.
        // LinkedHashMap: 정책이 요청 순서대로 검사해 첫 초과 파일이 결정적으로 보고되게 한다.
        Map<String, Content> contents = new LinkedHashMap<>();
        for (FolderPlan folder : folders) {
            for (String fileId : folder.fileIds()) {
                Content content = contentRepository.findById(fileId)
                        .orElseThrow(() -> new ContentNotFoundException(fileId));
                if (!content.isOwnedBy(memberId)) {
                    throw new ContentAccessDeniedException();
                }
                contents.put(fileId, content);
            }
        }

        // 진행 중 동일 요청 중복 방지(2.0 호환) — 앱이 재시도·재진입으로 같은 요청을 다시 보내도 이중 차감되지 않게,
        // 같은 파일 집합(순서·중복 무관)의 진행 중 일반 생성 잡이 있는 폴더는 새 잡 없이 그 잡을 돌려준다.
        // 소유권 검증 뒤에 판정해 남의 파일 ID 로 잡을 받아가는 경로가 없고, 조회도 본인 잡으로 한정한다.
        // 판정·저장이 원자적이지 않아 동시 요청은 막지 못한다 — 순차 재요청만 대상이다.
        Map<Set<String>, QuizGenerationJob> unfinishedByFiles = new HashMap<>();
        List<QuizGenerationJob> unfinished = reuseUnfinished
                ? jobRepository.findAllUnfinishedByMemberId(memberId) : List.of();
        for (QuizGenerationJob job : unfinished) {
            // 재생성 잡은 사용자가 고른 파일 묶음이 아니라 같은 요청이 될 수 없다.
            // 리그 문제집이 될 잡(리그 v3)도 아니다 — 받아 가면 숨겨진 리그 문제집을 기다리게 된다.
            if (job.isRegeneration() || isLeagueJob(job.getId())) {
                continue;
            }
            Set<String> fileIds = job.getFiles().stream()
                    .map(QuizGenerationJob.JobFile::getFileId)
                    .collect(Collectors.toSet());
            unfinishedByFiles.putIfAbsent(fileIds, job);
        }
        StartedJob[] results = new StartedJob[folders.size()];
        List<FolderPlan> newFolders = new ArrayList<>();
        List<Integer> newFolderIndexes = new ArrayList<>();
        for (int i = 0; i < folders.size(); i++) {
            QuizGenerationJob existing = unfinishedByFiles.get(Set.copyOf(folders.get(i).fileIds()));
            if (existing != null) {
                results[i] = new StartedJob(existing.getFolderName(), existing.getId(), existing.getStatus());
            } else {
                newFolders.add(folders.get(i));
                newFolderIndexes.add(i);
            }
        }
        // 전부 중복이면 공정사용·측정·차감 모두 없이 기존 잡만 돌려준다.
        if (newFolders.isEmpty()) {
            return List.of(results);
        }

        // 일일 공정사용 가드(2026-10 개편) — 토큰 상한 철폐 후 유일한 생성량 가드(무료·프리미엄 공통).
        // 검사·기록이 원자적이지 않아 동시 요청이 한도를 수 파일 넘길 수 있다 — 남용 방어선이라 수용한다.
        // 중복 폴더는 세지 않는다 — 그 파일은 기존 잡으로 이미 사용량에 집계돼 있다.
        fairUsePolicy.check(memberId, newFolders.stream().mapToInt(f -> f.fileIds().size()).sum());

        // 토큰 비례 과금(2026-10 개편) — 토큰은 업로드(complete·노션 가져오기) 때 재어 저장된 값을 쓴다(DEV-645).
        // 앱이 업로드 응답으로 안내한 크레딧과 차감이 같아야 하므로 저장값이 있으면 다시 재지 않는다.
        // 저장값이 없는 파일(배포 전 업로드 등)은 거부하지 않고 여기서 잰다(2.0 호환) — measure 가 값을 파일에 기록한다.
        // 측정은 공정사용 검사 뒤 — 거절될 요청에 provider 호출 비용을 쓰지 않는다. 측정 실패는 차감·잡 생성 전이라
        // 요청 전체가 부분 성공 없이 거절된다. 같은 파일이 여러 폴더에 있어도 한 번만 재고 환산한다.
        Map<String, Integer> creditsByFile = new LinkedHashMap<>();
        for (FolderPlan folder : newFolders) {
            for (String fileId : folder.fileIds()) {
                if (!creditsByFile.containsKey(fileId)) {
                    creditsByFile.put(fileId, pricing.creditsFor(inputTokensOf(memberId, contents.get(fileId))));
                }
            }
        }

        // 잡 객체를 먼저 만들어 잡 ID를 확보한다(아직 저장 전) — 과금 원장이 잡 ID를 키로 버킷별 차감 행을 남기고,
        // 정산·취소가 그 행을 되읽어 차감된 버킷으로 환불하기 때문이다(DEV-518).
        // 같은 파일이 여러 폴더에 들어가면 폴더마다 생성(LLM 호출)이 일어나므로 중복 제거 없이 과금한다.
        // 파일별 차감량은 잡 파일에 스냅샷한다 — 정산 환불이 측정 재실행 없이 이 값을 쓴다.
        List<QuizGenerationJob> jobs = new ArrayList<>();
        for (FolderPlan folder : newFolders) {
            List<QuizGenerationJob.JobFile> files = folder.fileIds().stream()
                    .map(fileId -> new QuizGenerationJob.JobFile(fileId, contents.get(fileId).getName(),
                            creditsByFile.get(fileId)))
                    .toList();
            jobs.add(QuizGenerationJob.start(memberId, resolveName(folder, contents), files, folder.source(),
                    nameOriginOf(folder)));
        }

        // 과금은 검증 통과 후·잡 저장 전 — 토큰 비례 크레딧 선차감(프리미엄은 무차감). 합계 부족이면 403이고 잡은 없다.
        generationBillingService.charge(memberId, jobs.stream()
                .map(job -> new JobCharge(job.getId(), job.totalCredits()))
                .toList());

        // 잡 저장 실패 시 선차감 크레딧을 복구한다. 트랜잭션이 없어 앞선 폴더는 이미 커밋됐을 수 있는데,
        // 커밋된 잡은 재기동 복구(SyncRecoveryRunner)가 job:{id} 멱등 키로 정산·환불한다. 따라서 여기서는
        // 아직 커밋되지 않은 잡만 취소한다 — 저장이 실패한 잡도 환불 키가 같아 복구 정산과 겹쳐도 이중 환불이 없다.
        List<StartedJob> started = new ArrayList<>();
        try {
            for (QuizGenerationJob job : jobs) {
                QuizGenerationJob saved = jobRepository.save(job);
                started.add(new StartedJob(saved.getFolderName(), saved.getId(), saved.getStatus()));
            }
        } catch (Exception e) {
            jobs.stream().skip(started.size()).forEach(job ->
                    generationBillingService.cancelCharge(memberId, job.getId(), job.totalCredits()));
            throw e;
        }

        try {
            beforeDispatch.accept(List.copyOf(started));
        } catch (RuntimeException e) {
            for (QuizGenerationJob job : jobs) {
                job.fail("생성 요청을 마무리하지 못했습니다.");
                jobRepository.save(job);
                generationBillingService.settle(memberId, job.getId(), job.totalCredits());
            }
            throw e;
        }

        started.forEach(job -> generationService.generateAsync(job.jobId()));
        // 응답은 요청 폴더 순서 — 중복 폴더 자리에는 기존 잡이 이미 들어 있다.
        for (int i = 0; i < started.size(); i++) {
            results[newFolderIndexes.get(i)] = started.get(i);
        }
        return List.of(results);
    }

    private boolean isLeagueJob(String jobId) {
        return hooks.stream().anyMatch(hook -> hook.folderPurpose(jobId) == QuizFolderPurpose.LEAGUE);
    }

    // 저장된 토큰이 있으면 그대로, 없으면 지금 잰다. 측정 실패는 잡이 없어 잡 실패 계측을 못 타므로 거절로 남긴다.
    private int inputTokensOf(String memberId, Content content) {
        if (content.getLlmInputTokens() != null) {
            return content.getLlmInputTokens();
        }
        try {
            return tokenPolicy.measure(content);
        } catch (TokenCountException e) {
            throw recordRejection(memberId, "token_count_failed", e);
        } catch (SourceParseException e) {
            throw recordRejection(memberId, "source_parse_failed", e);
        }
    }

    // 요청 시점 거절(토큰 측정 실패 등)은 잡이 없어 잡 실패 계측(QuizGenerationService)을 타지 않는다 — 여기서 같은
    // PostHog 이벤트·실패 카운터에 남겨 "시도했다가 튕긴 사용자"가 관측에서 증발하지 않게 한다 (거절 자체는 정상
    // 동작이라 ERROR 가 아닌 WARN — Sentry 로 승격되지 않고 Loki 에만 남는다). reason 은 API 응답 code 의 소문자.
    private <T extends RuntimeException> T recordRejection(String memberId, String reason, T e) {
        log.warn("퀴즈 생성 요청 거절: member={}, reason={}, detail={}", memberId, reason, e.getMessage());
        analytics.quizGenerationFailed(memberId, reason);
        meterRegistry.counter("quiz.generation.failed", "stage", "request", "reason", reason).increment();
        return e;
    }

    // 사용자가 요청에 이름을 넣었으면 USER — 생성 완료 후 AI 제목(DEV-567)으로 덮어쓰지 않는다.
    private static FolderNameOrigin nameOriginOf(FolderPlan folder) {
        return folder.name() != null && !folder.name().isBlank()
                ? FolderNameOrigin.USER : FolderNameOrigin.AUTO;
    }

    // name 생략 시: 이미지(스캔 PDF)는 사진 임시 이름(KST 날짜), 그 외 파일 1개면 콘텐츠명,
    // N개면 "{첫 콘텐츠명} 외 {N-1}개". 파일 유래 이름만 확장자를 제거하고, 노션 페이지 제목은 그대로 둔다 (DEV-293).
    private String resolveName(FolderPlan folder, Map<String, Content> contents) {
        if (folder.name() != null && !folder.name().isBlank()) {
            return namingPolicy.fromUserInput(folder.name());
        }
        // 이미지 묶음의 파일명은 클라 합성 PDF 이름(images.pdf)이라 무의미하다 — 서버가 짓는다(DEV-567).
        if (folder.source() == GenerationSource.IMAGE) {
            return namingPolicy.forImages(LocalDate.ofInstant(clock.instant(), KST));
        }
        Content firstContent = contents.get(folder.fileIds().getFirst());
        String first = firstContent.isFromNotion()
                ? namingPolicy.fromNotionTitle(firstContent.getName())
                : namingPolicy.fromFileName(firstContent.getName());
        return namingPolicy.compose(first, folder.fileIds().size() - 1);
    }

    public QuizGenerationJob getJob(String memberId, String jobId) {
        QuizGenerationJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new QuizGenerationJobNotFoundException(jobId));
        if (!job.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        return job;
    }
}
