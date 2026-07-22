package kr.moondeuk.api.review.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionObjectType;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.review.application.dto.StartedJob;
import kr.moondeuk.api.review.domain.QuizGenerationJob;
import kr.moondeuk.api.review.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.domain.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.exception.QuizGenerationJobNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewServiceTest {

    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    InMemoryJobRepository jobRepository;
    RecordingGenerationService generationService;
    ReviewService reviewService;

    NotionConnection connection;

    @BeforeEach
    void setUp() {
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        jobRepository = new InMemoryJobRepository();
        generationService = new RecordingGenerationService();
        reviewService = new ReviewService(
                connectionRepository, pageRepository, jobRepository, generationService);

        connection = connectionRepository.save(
                NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
        pageRepository.replaceAllForConnection(connection.getId(), List.of(
                NotionPage.of(connection.getId(), "page-1", null, NotionObjectType.PAGE, "1주차"),
                NotionPage.of(connection.getId(), "page-2", null, NotionObjectType.PAGE, "2주차")));
    }

    @Nested
    class 노션_퀴즈_생성_시작 {

        @Test
        void 페이지마다_잡을_하나씩_만들고_비동기로_발사한다() {
            // when
            List<StartedJob> started = reviewService.startNotionGeneration(
                    "member-1", connection.getId(), List.of("page-1", "page-2"));

            // then
            assertThat(started).hasSize(2);
            assertThat(started).extracting(StartedJob::notionPageId)
                    .containsExactly("page-1", "page-2");
            assertThat(started).extracting(StartedJob::status)
                    .containsOnly(QuizGenerationStatus.PENDING);
            started.forEach(job -> {
                QuizGenerationJob saved = jobRepository.findById(job.jobId()).orElseThrow();
                assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.PENDING);
                assertThat(saved.getMemberId()).isEqualTo("member-1");
            });
            assertThat(generationService.firedJobIds)
                    .containsExactlyElementsOf(started.stream().map(StartedJob::jobId).toList());
        }

        @Test
        void 없는_커넥션이면_ConnectionNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startNotionGeneration(
                    "member-1", "unknown", List.of("page-1")))
                    .isInstanceOf(ConnectionNotFoundException.class);
        }

        @Test
        void 타인의_커넥션이면_ConnectionAccessDeniedException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startNotionGeneration(
                    "member-2", connection.getId(), List.of("page-1")))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }

        @Test
        void REVOKED_커넥션이면_ConnectionRevokedException을_던진다() {
            // given
            connection.revoke();

            // when & then
            assertThatThrownBy(() -> reviewService.startNotionGeneration(
                    "member-1", connection.getId(), List.of("page-1")))
                    .isInstanceOf(ConnectionRevokedException.class);
        }

        @Test
        void 페이지_목록이_비면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startNotionGeneration(
                    "member-1", connection.getId(), List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 캐시에_없는_페이지가_하나라도_있으면_잡을_전혀_만들지_않는다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startNotionGeneration(
                    "member-1", connection.getId(), List.of("page-1", "ghost-page")))
                    .isInstanceOf(NotionPageNotFoundException.class);
            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }
    }

    @Nested
    class 잡_폴링 {

        @Test
        void 소유한_잡을_조회한다() {
            // given
            QuizGenerationJob job = jobRepository.save(
                    QuizGenerationJob.start("member-1", connection.getId(), "page-1"));

            // when
            QuizGenerationJob found = reviewService.getJob("member-1", job.getId());

            // then
            assertThat(found.getId()).isEqualTo(job.getId());
        }

        @Test
        void 없는_잡이면_QuizGenerationJobNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.getJob("member-1", "unknown"))
                    .isInstanceOf(QuizGenerationJobNotFoundException.class);
        }

        @Test
        void 타인의_잡이면_ConnectionAccessDeniedException을_던진다() {
            // given
            QuizGenerationJob job = jobRepository.save(
                    QuizGenerationJob.start("member-1", connection.getId(), "page-1"));

            // when & then
            assertThatThrownBy(() -> reviewService.getJob("member-2", job.getId()))
                    .isInstanceOf(ConnectionAccessDeniedException.class);
        }
    }

    static class RecordingGenerationService extends NotionQuizGenerationService {

        final List<String> firedJobIds = new ArrayList<>();

        RecordingGenerationService() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public void generateAsync(String jobId) {
            firedJobIds.add(jobId);
        }
    }

    static class InMemoryConnectionRepository implements NotionConnectionRepository {

        private final Map<String, NotionConnection> store = new HashMap<>();

        @Override
        public NotionConnection save(NotionConnection connection) {
            store.put(connection.getId(), connection);
            return connection;
        }

        @Override
        public Optional<NotionConnection> findById(String connectionId) {
            return Optional.ofNullable(store.get(connectionId));
        }

        @Override
        public Optional<NotionConnection> findByMemberIdAndWorkspaceId(String memberId, String workspaceId) {
            return Optional.empty();
        }

        @Override
        public List<NotionConnection> findAllByMemberId(String memberId) {
            return List.of();
        }

        @Override
        public int markSyncing(String connectionId) {
            return 0;
        }

        @Override
        public int markAllSyncingAsFailed() {
            return 0;
        }
    }

    static class InMemoryPageRepository implements NotionPageRepository {

        private final Map<String, List<NotionPage>> store = new HashMap<>();

        @Override
        public void replaceAllForConnection(String connectionId, List<NotionPage> pages) {
            store.put(connectionId, new ArrayList<>(pages));
        }

        @Override
        public List<NotionPage> findAllByConnectionId(String connectionId) {
            return store.getOrDefault(connectionId, List.of());
        }

        @Override
        public Optional<NotionPage> findByConnectionIdAndNotionPageId(String connectionId, String notionPageId) {
            return findAllByConnectionId(connectionId).stream()
                    .filter(p -> p.getNotionPageId().equals(notionPageId))
                    .findFirst();
        }
    }

    static class InMemoryJobRepository implements QuizGenerationJobRepository {

        private final Map<String, QuizGenerationJob> store = new HashMap<>();

        @Override
        public QuizGenerationJob save(QuizGenerationJob job) {
            store.put(job.getId(), job);
            return job;
        }

        @Override
        public Optional<QuizGenerationJob> findById(String jobId) {
            return Optional.ofNullable(store.get(jobId));
        }

        @Override
        public int markAllUnfinishedAsFailed() {
            return 0;
        }

        int count() {
            return store.size();
        }
    }
}
