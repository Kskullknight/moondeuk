package kr.moondeuk.api.review.generation.application;

import io.micrometer.core.instrument.MeterRegistry;
import kr.moondeuk.api.billing.application.GenerationBillingService;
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
import kr.moondeuk.api.review.generation.exception.LlmInputTokenLimitExceededException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.content.exception.SourceSizeLimitExceededException;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private final LlmInputTokenPolicy tokenPolicy;
    private final GenerationRouter router;
    private final PostHogAnalytics analytics;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    // 이미 업로드된 file(콘텐츠)들로부터 폴더 단위로 퀴즈 생성을 시작한다.
    // 검증은 원자적 — 전 폴더의 전 파일을 먼저 확인하고, 하나라도 실패하면 잡을 전혀 만들지 않는다.
    // 트랜잭션을 걸지 않아 각 save가 즉시 커밋되고, 그 뒤에 비동기를 발사해도 잡 조회 레이스가 없다.
    public List<StartedJob> startGeneration(String memberId, List<FolderPlan> folders) {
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

        // LLM 입력 토큰 정책(DEV-447) — 소유권 검증 후·과금 전에 검사해, 남의 파일 정보가 새지 않고 초과 파일로 과금되지도 않는다.
        // 같은 파일이 여러 폴더에 있어도 한 번만 센다(과금은 폴더마다 세는 것과 별개) — contents 는 fileId 로 묶인 Map 이다.
        // 분할 경로(cluster·PDF 슬라이스)도 문서 전체 토큰 상한을 그대로 적용한다(2026-09-14 결정) — 대용량 문서는 문 앞에서 거부.
        try {
            contents.values().forEach(content -> {
                // 문서 바이트 상한(4.5MB)은 통째(WHOLE_FILE) 경로에만 건다 — 분할 경로 PDF 는 슬라이스가 4.5MB 이하이고,
                // 이미지 위주 대용량 PDF 가 토큰 게이트는 통과할 수 있다(DEV-422).
                if (router.route(content) == GenerationRoute.WHOLE_FILE) {
                    tokenPolicy.checkDocumentBytes(content);
                }
                tokenPolicy.check(content);
            });
        } catch (SourceSizeLimitExceededException e) {
            throw recordRejection(memberId, "source_size_exceeded", e);
        } catch (LlmInputTokenLimitExceededException e) {
            throw recordRejection(memberId, "llm_input_token_exceeded", e);
        } catch (SourceParseException e) {
            throw recordRejection(memberId, "source_parse_failed", e);
        } catch (TokenCountException e) {
            throw recordRejection(memberId, "token_count_failed", e);
        }

        // 잡 객체를 먼저 만들어 잡 ID를 확보한다(아직 저장 전) — 과금 원장이 잡 ID를 키로 버킷별 차감 행을 남기고,
        // 정산·취소가 그 행을 되읽어 차감된 버킷으로 환불하기 때문이다(DEV-518).
        // 같은 파일이 여러 폴더에 들어가면 폴더마다 생성(LLM 호출)이 일어나므로 중복 제거 없이 센다.
        List<QuizGenerationJob> jobs = new ArrayList<>();
        for (FolderPlan folder : folders) {
            List<QuizGenerationJob.JobFile> files = folder.fileIds().stream()
                    .map(fileId -> new QuizGenerationJob.JobFile(fileId, contents.get(fileId).getName()))
                    .toList();
            jobs.add(QuizGenerationJob.start(memberId, resolveName(folder, contents), files, folder.source(),
                    nameOriginOf(folder)));
        }

        // 과금은 검증 통과 후·잡 저장 전 — 파일당 1크레딧 선차감(구독 크레딧 먼저). 합계 부족이면 403이고 잡은 없다.
        generationBillingService.charge(memberId, jobs.stream()
                .map(job -> new JobCharge(job.getId(), job.getFiles().size()))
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
                    generationBillingService.cancelCharge(memberId, job.getId(), job.getFiles().size()));
            throw e;
        }

        started.forEach(job -> generationService.generateAsync(job.jobId()));
        return started;
    }

    // 요청 시점 거절(400·502)은 잡이 없어 잡 실패 계측(QuizGenerationService)을 타지 않는다 — 여기서 같은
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
