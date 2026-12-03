package kr.moondeuk.api.support;

import kr.moondeuk.api.billing.infrastructure.persistence.JpaMemberSubscriptionRepository;
import kr.moondeuk.api.billing.infrastructure.persistence.JpaRevenueCatEventRepository;
import kr.moondeuk.api.credit.infrastructure.persistence.JpaCreditTransactionRepository;
import kr.moondeuk.api.credit.infrastructure.persistence.JpaMemberCreditRepository;
import kr.moondeuk.api.connection.repository.NotionConnectionRepositoryImpl;
import kr.moondeuk.api.connection.repository.NotionPageRepositoryImpl;
import kr.moondeuk.api.content.repository.ContentRepositoryImpl;
import kr.moondeuk.api.content.repository.NotionImageRepositoryImpl;
import kr.moondeuk.api.exam.repository.ExamRepositoryImpl;
import kr.moondeuk.api.invite.infrastructure.persistence.JpaInviteCodeRepository;
import kr.moondeuk.api.invite.infrastructure.persistence.JpaInviteRedemptionRepository;
import kr.moondeuk.api.member.infrastructure.persistence.JpaMemberRepository;
import kr.moondeuk.api.member.infrastructure.persistence.JpaRefreshTokenRepository;
import kr.moondeuk.api.push.reminder.repository.ReminderSegmentReaderImpl;
import kr.moondeuk.api.push.restart.repository.LockscreenRestartTargetReaderImpl;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationWindowRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository;
import kr.moondeuk.api.review.generation.queue.repository.QueueSweepRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobProgressRepositoryImpl;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepositoryImpl;
import kr.moondeuk.api.review.quiz.repository.FolderProgressReaderImpl;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepositoryImpl;
import kr.moondeuk.api.review.report.repository.FolderReportRepositoryImpl;
import kr.moondeuk.api.review.report.repository.ReportFreeTrialRepositoryImpl;
import kr.moondeuk.api.league.repository.LeagueRepositoryImpl;
import kr.moondeuk.api.league.repository.LeagueParticipantRepositoryImpl;
import kr.moondeuk.api.league.repository.LeagueAttemptRepositoryImpl;
import kr.moondeuk.api.league.repository.LeagueFolderReaderImpl;
import kr.moondeuk.api.league.repository.LeagueImportRepositoryImpl;
import kr.moondeuk.api.review.reviewcard.repository.QuizReviewAccessReaderImpl;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepositoryImpl;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReaderImpl;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepositoryImpl;
import kr.moondeuk.api.review.summary.repository.ReviewSummaryReaderImpl;
import kr.moondeuk.api.review.topic.repository.ConceptRepositoryImpl;
import kr.moondeuk.api.review.topic.repository.TopicRepositoryImpl;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

/**
 * 영속성(@DataJpaTest) 테스트 공용 베이스.
 *
 * <p>클래스마다 자기 리포지토리만 @Import하면 컨텍스트 캐시 키가 갈라져 클래스 수만큼
 * 컨텍스트가 부팅되므로, 전 도메인 리포지토리 구현체를 여기서 한 번에 올려
 * <b>모든 영속성 테스트가 하나의 컨텍스트를 재사용</b>하게 한다.
 * 서브클래스에는 클래스 레벨 컨텍스트 설정(@Import 포함)을 추가하지 말 것.
 *
 * <p>@DataJpaTest는 테스트별 트랜잭션 롤백이므로 컨텍스트를 공유해도 데이터 간섭이 없다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
        NotionConnectionRepositoryImpl.class,
        NotionPageRepositoryImpl.class,
        ContentRepositoryImpl.class,
        NotionImageRepositoryImpl.class,
        JpaInviteCodeRepository.class,
        JpaInviteRedemptionRepository.class,
        JpaMemberRepository.class,
        JpaRefreshTokenRepository.class,
        QuizReviewAccessReaderImpl.class,
        QuizFolderRepositoryImpl.class,
        ReviewCardRepositoryImpl.class,
        TodayReviewReaderImpl.class,
        FolderProgressReaderImpl.class,
        ReviewLogRepositoryImpl.class,
        ReviewSummaryReaderImpl.class,
        QuizGenerationJobRepositoryImpl.class,
        QuizGenerationJobProgressRepositoryImpl.class,
        ExamRepositoryImpl.class,
        JpaMemberSubscriptionRepository.class,
        JpaRevenueCatEventRepository.class,
        JpaMemberCreditRepository.class,
        JpaCreditTransactionRepository.class,
        ReminderSegmentReaderImpl.class,
        LockscreenRestartTargetReaderImpl.class,
        TopicRepositoryImpl.class,
        ConceptRepositoryImpl.class,
        FolderReportRepositoryImpl.class,
        ReportFreeTrialRepositoryImpl.class,
        LeagueRepositoryImpl.class,
        LeagueParticipantRepositoryImpl.class,
        LeagueAttemptRepositoryImpl.class,
        LeagueFolderReaderImpl.class,
        LeagueImportRepositoryImpl.class,
        GenerationWindowRepository.class,
        kr.moondeuk.api.review.generation.queue.repository.FairReleaseRepository.class,
        GenerationChunkingRepository.class,
        GenerationChunkRepository.class,
        GenerationBatchRepository.class,
        QueueJobRepository.class,
        QueueSweepRepository.class
})
public abstract class AbstractPersistenceTest extends AbstractIntegrationTest {
}
