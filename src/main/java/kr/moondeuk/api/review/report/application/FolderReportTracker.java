package kr.moondeuk.api.review.report.application;

import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportCompletedEvent;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

// 회독 완료 판정(DEV-631). 채점 커밋 뒤(ReviewCardController)와 생성 잡 성공 뒤(JobCompletion, DEV-698) 호출된다 — 채점 트랜잭션 안에서
// 부르면 동시 채점들이 서로의 기록을 못 봐 마지막 퀴즈가 동시에 풀릴 때 완료를 놓친다.
// 전체를 한 트랜잭션으로 묶지 않는다: 시작 경쟁의 uk 충돌이 묶인 트랜잭션 전체를 롤백시키기 때문.
// 각 저장은 저장소 기본 트랜잭션으로 돌고, 중복 시작은 uk(folder_id, cycle_no)가 한 행으로 막는다.
// 실패는 삼킨다(채점 204 불변, DEV-528의 reschedule과 같은 계약) — 놓친 완료는 다음 채점이 복구한다.
// 완료는 조건부 UPDATE 로 한 번만 전이되고, 전이에 성공한 호출만 완료 사건을 발행한다(DEV-632 — 푸시 중복 방지).
@Service
public class FolderReportTracker {

    private static final Logger log = LoggerFactory.getLogger(FolderReportTracker.class);

    private final FolderReportRepository folderReportRepository;
    private final FolderReportQueryReader reader;
    private final ApplicationEventPublisher eventPublisher;
    private final QuizFolderRepository quizFolderRepository;

    public FolderReportTracker(FolderReportRepository folderReportRepository,
                               FolderReportQueryReader reader,
                               ApplicationEventPublisher eventPublisher,
                               QuizFolderRepository quizFolderRepository) {
        this.folderReportRepository = folderReportRepository;
        this.reader = reader;
        this.eventPublisher = eventPublisher;
        this.quizFolderRepository = quizFolderRepository;
    }

    public void track(String quizId) {
        try {
            String folderId = reader.folderIdOfQuiz(quizId);
            if (folderId != null) {
                trackOrThrow(folderId);
            }
        } catch (RuntimeException e) {
            log.warn("회독 완료 판정 실패 — 다음 채점에서 재시도된다. quizId={}", quizId, e);
        }
    }

    // 생성 잡 성공 직후(DEV-698) — 생성 중엔 판정을 건너뛰므로, 그동안 다 풀어 둔 문제집은 더 풀 문제가 없어 채점이 안 일어나
    // 회독이 멈춘다. 생성 중 표식이 풀린 뒤 폴더로 한 번 판정한다. 규칙은 채점 판정과 같고 실패는 똑같이 삼킨다.
    public void trackFolder(String folderId) {
        try {
            trackOrThrow(folderId);
        } catch (RuntimeException e) {
            log.warn("회독 완료 판정 실패 — 다음 채점에서 재시도된다. folderId={}", folderId, e);
        }
    }

    private void trackOrThrow(String folderId) {
        int total = reader.countCurrentQuizzes(folderId);
        if (total == 0) {
            return;
        }
        // 생성 중 폴더(DEV-694)는 문항이 아직 붙는 중이라 분모가 확정되지 않았다 — 잡 성공 직후(trackFolder)에 판정한다
        if (reader.isGenerating(folderId)) {
            return;
        }
        List<FolderReport> history = folderReportRepository.findAllByFolderId(folderId);
        Instant regeneratedAt = quizFolderRepository.regenerationState(folderId).regeneratedAt();
        FolderReport existing = history.stream().filter(FolderReport::isInProgress).findFirst().orElse(null);
        // 경쟁(DEV-634): 이전 호출이 폴더 상태(재생성 전)를 읽은 뒤 재생성이 커밋되고, 그 호출이 낡은 스냅샷으로 진행 중 행을
        // 넣을 수 있다. 재생성 커밋은 진행 중 행을 지우므로 최신 재생성보다 이른 스냅샷의 진행 중 행은 그 이전에 만들어진 낡은 행이다
        // — 창 하한이 옛 세트 풀이를 삼키니 지우고 새 스냅샷으로 다시 시작한다.
        if (existing != null && existing.isStaleAgainst(regeneratedAt)) {
            folderReportRepository.deleteInProgress(folderId);
            history = folderReportRepository.findAllByFolderId(folderId);
            existing = null;
        }
        FolderReport inProgress = existing != null ? existing : startNextCycle(folderId, history, regeneratedAt);
        if (inProgress == null) {
            return;
        }
        // 창 하한은 회독 시작 때 찍은 재생성 시각 스냅샷까지 반영한다(DEV-634)
        if (reader.countSolvedSince(folderId, inProgress.windowFrom(history)) >= total) {
            // 초 단위 절삭 — review_log.reviewed_at(timestamp, 소수초 없음)과 정밀도를 맞춘다.
            // 안 맞추면 방금 저장한 메모리 periodStart(마이크로초)가 DB 행보다 미래가 돼
            // 완료 직후 같은 초의 풀이가 다음 회독 판정에서 빠진다.
            boolean completed = folderReportRepository.completeIfInProgress(inProgress.getId(),
                    Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            if (completed) {
                eventPublisher.publishEvent(new FolderReportCompletedEvent(
                        inProgress.getId(), folderId, inProgress.getCycleNo()));
            }
        }
    }

    // 회독 시작은 직전 리포트 완료 뒤 그 폴더의 첫 회독 풀이 시각, 첫 회독은 폴더의 첫 회독 풀이 시각(DEV-659).
    // 판정은 풀이 기록 뒤에 돌므로 첫 풀이는 항상 있다 — 없으면(구채점만 있는 폴더) 리포트를 만들지 않는다.
    // 폴더의 재생성 시각을 회독 행에 스냅샷으로 남긴다 — 옛 세트 풀이가 새 회독으로 새지 않게 하한을 올리고(DEV-634),
    // 이후 재생성이 또 일어나도 이 회독의 창은 그대로다.
    private FolderReport startNextCycle(String folderId, List<FolderReport> history, Instant regeneratedAt) {
        int nextCycleNo = FolderReport.nextCycleNo(history);
        Instant periodStart = reader.firstSolvedAfter(folderId, FolderReport.nextCycleWindowFrom(history, regeneratedAt))
                .orElse(null);
        if (periodStart == null) {
            return null;
        }
        try {
            return folderReportRepository.save(FolderReport.start(folderId, nextCycleNo, periodStart, regeneratedAt));
        } catch (DataIntegrityViolationException raced) {
            return folderReportRepository.findInProgress(folderId).orElse(null);
        }
    }
}
