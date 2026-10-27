package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.api.dto.RegenerationStartedResponse;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository.RegenerationState;
import kr.moondeuk.api.review.report.application.FolderReportQueryService;
import kr.moondeuk.api.review.report.application.RegenerationAccessPolicy;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.exception.RegenerationInProgressException;
import kr.moondeuk.api.review.report.exception.ReportAlreadyRegeneratedException;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader.SolvedQuizRow;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

// 약점 재생성 시작(DEV-634). 의도적으로 @Transactional 이 아니다(읽기·검증만 읽기 전용 TransactionTemplate) — 폴더 선점과 잡 저장이 각자 커밋된 뒤에야
// 비동기 실행을 시작해야 하고(ReviewService.startGeneration 과 같은 모양), 선점은 조건부 UPDATE 한 방이라 별도 트랜잭션이 필요 없다.
@Slf4j
@Service
public class QuizRegenerationService {

    private final FolderReportQueryService reportQueryService;
    private final FolderReportRepository folderReportRepository;
    private final QuizFolderRepository quizFolderRepository;
    private final FolderReportQueryReader reader;
    private final RegenerationAccessPolicy regenerationPolicy;
    private final QuizGenerationJobRepository jobRepository;
    private final QuizRegenerationRunner runner;
    private final TransactionTemplate readTransaction;

    public QuizRegenerationService(FolderReportQueryService reportQueryService,
                                   FolderReportRepository folderReportRepository,
                                   QuizFolderRepository quizFolderRepository,
                                   FolderReportQueryReader reader,
                                   RegenerationAccessPolicy regenerationPolicy,
                                   QuizGenerationJobRepository jobRepository,
                                   QuizRegenerationRunner runner,
                                   PlatformTransactionManager transactionManager) {
        this.reportQueryService = reportQueryService;
        this.folderReportRepository = folderReportRepository;
        this.quizFolderRepository = quizFolderRepository;
        this.reader = reader;
        this.regenerationPolicy = regenerationPolicy;
        this.jobRepository = jobRepository;
        this.runner = runner;
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
    }

    public RegenerationStartedResponse start(String memberId, String reportId) {
        // 읽기·검증은 읽기 전용 트랜잭션 안 — 폴더 도메인이 lazy 컬렉션을 매핑한다(OSIV 에 기대지 않는다).
        // 잡 저장·선점은 이 블록 밖에서 각자 커밋돼야 한다(아래 순서 주석).
        Validated validated = readTransaction.execute(status -> validate(memberId, reportId));
        FolderReport report = validated.report();
        String folderId = report.getFolderId();

        QuizGenerationJob job = QuizGenerationJob.startRegeneration(memberId, validated.folderName(), folderId,
                reportId);
        // 잡을 먼저 저장한다 — 선점 UPDATE 는 "폴더가 가리키는 잡이 PENDING/RUNNING 인가"로 진행 중을 판단하므로,
        // 선점이 먼저 커밋되고 잡 행이 아직 없으면 동시 요청이 그 틈에 선점을 가로챈다.
        jobRepository.save(job);
        boolean claimed;
        try {
            claimed = quizFolderRepository.claimRegeneration(folderId, job.getId(), report.getCompletedAt());
        } catch (RuntimeException e) {
            discard(job, e);
            throw e;
        }
        if (!claimed) {
            // 선점에 진 잡은 실행되지 않는다 — 행을 지워 폴더당 활성 재생성 잡이 하나로 보이게 한다
            RuntimeException conflict = claimConflict(report);
            discard(job, conflict);
            throw conflict;
        }
        runner.regenerateAsync(job.getId());
        return new RegenerationStartedResponse(job.getId(), folderId);
    }

    private record Validated(FolderReport report, String folderName) {
    }

    private Validated validate(String memberId, String reportId) {
        // 존재·소유·완료 확인은 상세 조회와 같은 규칙(404/403)
        FolderReportQueryService.OwnedReport owned = reportQueryService.findOwnedCompletedWithFolder(memberId,
                reportId);
        FolderReport report = owned.report();
        String folderId = report.getFolderId();

        List<FolderReport> history = folderReportRepository.findAllByFolderId(folderId);
        RegenerationState state = quizFolderRepository.regenerationState(folderId);
        List<SolvedQuizRow> rows = reader.solvedInWindow(folderId, report.windowFrom(history),
                report.getCompletedAt());
        boolean hasWeak = FolderReportQueryReader.hasWeakConcept(
                FolderReportQueryReader.lastByQuiz(rows).values());

        regenerationPolicy.assertCanStart(memberId, report, history, state, hasWeak);
        return new Validated(report, owned.folder().getName());
    }

    // 선점 실패 사유 — 검증 뒤 앞선 재생성이 이 리포트 이후로 끝났으면(선점 SQL 의 regenerated_at 가드) 409 이미 재생성,
    // 아니면 진행 중인 잡이 쥐고 있다
    private RuntimeException claimConflict(FolderReport report) {
        try {
            RegenerationState state = quizFolderRepository.regenerationState(report.getFolderId());
            if (RegenerationAccessPolicy.alreadyRegenerated(report, state)) {
                return new ReportAlreadyRegeneratedException(report.getId());
            }
        } catch (RuntimeException e) {
            log.warn("선점 실패 사유 조회 실패 — 진행 중으로 응답한다: reportId={}", report.getId(), e);
        }
        return new RegenerationInProgressException(report.getFolderId());
    }

    // 실행되지 않을 잡 행을 지운다. 지우기가 실패해도 클라이언트는 원래 응답(409·원래 오류)을 받아야 하므로 삼키고 원래 예외에 붙인다 —
    // 남은 PENDING 행은 재기동 복구가 FAILED 로 정리한다
    private void discard(QuizGenerationJob job, RuntimeException original) {
        try {
            jobRepository.deleteById(job.getId());
        } catch (RuntimeException e) {
            log.error("선점 못 한 재생성 잡 삭제 실패: jobId={}", job.getId(), e);
            original.addSuppressed(e);
        }
    }
}
