package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * DEV-634 재생성 교체 트랜잭션 — 옛 개념 퀴즈 soft-delete·새 개념 행·새 퀴즈·카드·진행 중 회독 삭제·regenerated_at·무료 체험 소비·
 * 잡 SUCCEEDED 를 한 트랜잭션으로 묶는다. 어느 단계든 실패하면 전부 되돌아가 폴더는 재생성 전 그대로다(§F-3).
 * 개념 없는 구 퀴즈는 교체 대상이 아니라 남는다. 옛 퀴즈의 review_log 는 지우지 않는다(옛 리포트 보존 §F-4).
 * 크레딧은 건드리지 않는다(§F-7).
 */
@Component
public class RegenerationCommitter {

    private final QuizFolderRepository quizFolderRepository;
    private final ConceptRepository conceptRepository;
    private final ReviewCardService reviewCardService;
    private final FolderReportRepository folderReportRepository;
    private final ReportFreeTrialRepository freeTrialRepository;
    private final QuizGenerationJobRepository jobRepository;

    public RegenerationCommitter(QuizFolderRepository quizFolderRepository, ConceptRepository conceptRepository,
                                 ReviewCardService reviewCardService, FolderReportRepository folderReportRepository,
                                 ReportFreeTrialRepository freeTrialRepository,
                                 QuizGenerationJobRepository jobRepository) {
        this.quizFolderRepository = quizFolderRepository;
        this.conceptRepository = conceptRepository;
        this.reviewCardService = reviewCardService;
        this.folderReportRepository = folderReportRepository;
        this.freeTrialRepository = freeTrialRepository;
        this.jobRepository = jobRepository;
    }

    /** @param consumeFreeTrial 무료 회원이 체험 리포트로 재생성했다 — 성공과 함께 1회 재생성을 쓴 것으로 기록한다 */
    public record Commit(String folderId, List<QuizCommand> quizzes, List<Concept> newConcepts,
                         boolean consumeFreeTrial, String memberId, Instant now) {

        public Commit {
            quizzes = List.copyOf(quizzes);
            newConcepts = List.copyOf(newConcepts);
        }
    }

    /**
     * 교체하고 잡을 SUCCEEDED 로 저장한다(§4.5 7단계까지 한 트랜잭션). 잡 저장이 실패하면 교체도 되돌아간다 —
     * 호출 측이 메모리의 잡을 FAILED 로 덮어써 저장한다.
     *
     * @return 새 퀴즈 id(추가 순)
     */
    @Transactional
    public List<String> commit(Commit commit, QuizGenerationJob job) {
        QuizFolder folder = quizFolderRepository.findById(commit.folderId())
                .orElseThrow(() -> new IllegalStateException("재생성 대상 폴더가 없습니다: " + commit.folderId()));
        List<String> oldIds = folder.getQuizzes().stream()
                .filter(quiz -> quiz.getConceptId() != null)
                .map(Quiz::getId)
                .toList();
        oldIds.forEach(folder::removeQuiz);

        if (!commit.newConcepts().isEmpty()) {
            conceptRepository.saveAll(commit.newConcepts());
        }
        List<String> newIds = new ArrayList<>(commit.quizzes().size());
        for (QuizCommand quiz : commit.quizzes()) {
            newIds.add(folder.addQuiz(quiz).getId());
        }
        // applyQuizzes 가 빠진 퀴즈를 soft-delete 하고 새 퀴즈를 붙인다(보기는 draftToQuiz 가 섞었다)
        quizFolderRepository.save(folder);
        reviewCardService.initializeCards(newIds, commit.now());
        // 옛 세트로 풀던 진행 중 회독은 버린다 — 완료 행(옛 리포트)은 보존
        folderReportRepository.deleteInProgress(commit.folderId());
        quizFolderRepository.markRegenerated(commit.folderId(), commit.now());
        if (commit.consumeFreeTrial()) {
            freeTrialRepository.markRegenerated(commit.memberId(), commit.now());
        }
        synchronized (job) {
            job.succeed(commit.folderId());
            jobRepository.save(job);
        }
        return newIds;
    }
}
