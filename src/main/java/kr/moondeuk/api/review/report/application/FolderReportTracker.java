package kr.moondeuk.api.review.report.application;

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

// 회독 완료 판정(DEV-631). 채점 커밋 뒤 호출된다(ReviewCardController) — 채점 트랜잭션 안에서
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

    public FolderReportTracker(FolderReportRepository folderReportRepository,
                               FolderReportQueryReader reader,
                               ApplicationEventPublisher eventPublisher) {
        this.folderReportRepository = folderReportRepository;
        this.reader = reader;
        this.eventPublisher = eventPublisher;
    }

    public void track(String quizId) {
        try {
            trackOrThrow(quizId);
        } catch (RuntimeException e) {
            log.warn("회독 완료 판정 실패 — 다음 채점에서 재시도된다. quizId={}", quizId, e);
        }
    }

    private void trackOrThrow(String quizId) {
        String folderId = reader.folderIdOfQuiz(quizId);
        if (folderId == null) {
            return;
        }
        int total = reader.countCurrentQuizzes(folderId);
        if (total == 0) {
            return;
        }
        List<FolderReport> history = folderReportRepository.findAllByFolderId(folderId);
        FolderReport inProgress = history.stream()
                .filter(FolderReport::isInProgress)
                .findFirst()
                .orElseGet(() -> startNextCycle(folderId, history));
        if (inProgress == null) {
            return;
        }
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
    private FolderReport startNextCycle(String folderId, List<FolderReport> history) {
        int nextCycleNo = history.isEmpty() ? 1 : history.get(0).getCycleNo() + 1;
        Instant previousCompletedAt = history.isEmpty() ? Instant.EPOCH : history.get(0).getCompletedAt();
        Instant periodStart = reader.firstSolvedAfter(folderId, previousCompletedAt).orElse(null);
        if (periodStart == null) {
            return null;
        }
        try {
            return folderReportRepository.save(FolderReport.start(folderId, nextCycleNo, periodStart));
        } catch (DataIntegrityViolationException raced) {
            return folderReportRepository.findInProgress(folderId).orElse(null);
        }
    }
}
