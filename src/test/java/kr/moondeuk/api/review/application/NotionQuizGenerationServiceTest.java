package kr.moondeuk.api.review.application;

import kr.moondeuk.api.connection.domain.ConnectionStatus;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionObjectType;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.NotionUnauthorizedException;
import kr.moondeuk.api.connection.infrastructure.notion.NotionApiClient;
import kr.moondeuk.api.connection.infrastructure.notion.NotionPageNode;
import kr.moondeuk.api.connection.infrastructure.notion.NotionWorkspaceInfo;
import kr.moondeuk.api.review.domain.QuizCommand;
import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.domain.QuizGenerationJob;
import kr.moondeuk.api.review.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.domain.SourceType;
import kr.moondeuk.api.review.repository.QuizFolderRepository;
import kr.moondeuk.api.review.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.review.infrastructure.ai.LlmClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class NotionQuizGenerationServiceTest {

    InMemoryJobRepository jobRepository;
    InMemoryFolderRepository folderRepository;
    InMemoryConnectionRepository connectionRepository;
    InMemoryPageRepository pageRepository;
    StubNotionApiClient notionApiClient;
    FakeS3ContentWriter s3ContentWriter;
    StubLlmClient llmClient;
    NotionQuizGenerationService generationService;

    NotionConnection connection;
    QuizGenerationJob job;

    @BeforeEach
    void setUp() {
        jobRepository = new InMemoryJobRepository();
        folderRepository = new InMemoryFolderRepository();
        connectionRepository = new InMemoryConnectionRepository();
        pageRepository = new InMemoryPageRepository();
        notionApiClient = new StubNotionApiClient();
        s3ContentWriter = new FakeS3ContentWriter();
        llmClient = new StubLlmClient();
        generationService = new NotionQuizGenerationService(
                jobRepository, folderRepository, connectionRepository, pageRepository,
                notionApiClient, s3ContentWriter, llmClient);

        connection = connectionRepository.save(
                NotionConnection.connect("member-1", "ws-1", "워크스페이스", "bot-1", "token-1"));
        pageRepository.replaceAllForConnection(connection.getId(), List.of(
                NotionPage.of(connection.getId(), "page-1", null, NotionObjectType.PAGE, "공부 노트")));
        job = jobRepository.save(
                QuizGenerationJob.start("member-1", connection.getId(), "page-1"));
    }

    @Nested
    class 생성_성공 {

        @Test
        void 추출_업로드_LLM을_거쳐_폴더를_만들고_잡이_SUCCEEDED가_된다() {
            // given
            notionApiClient.markdown = "# 공부 노트\n\n내용";
            llmClient.commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(job.getProgress()).isEqualTo(100);
            QuizFolder folder = folderRepository.findById(job.getFolderId()).orElseThrow();
            assertThat(folder.getOwnerId()).isEqualTo("member-1");
            assertThat(folder.getSourceType()).isEqualTo(SourceType.NOTION);
            assertThat(folder.getSourceId()).isEqualTo("page-1");
            assertThat(folder.getName()).isEqualTo("공부 노트");
            assertThat(folder.getQuizzes()).hasSize(1);
        }

        @Test
        void 진행률이_30_50_80을_거쳐_100으로_기록된다() {
            // given
            llmClient.commands = List.of(new QuizCommand("q", "a"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(jobRepository.progressHistory).containsSubsequence(30, 50, 80, 100);
        }

        @Test
        void 마크다운은_S3에_올리고_그_URL과_빈_query로_LLM을_부른다() {
            // given
            notionApiClient.markdown = "# 내용";
            llmClient.commands = List.of(new QuizCommand("q", "a"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(s3ContentWriter.lastKey).startsWith("notion/member-1/").endsWith(".md");
            assertThat(s3ContentWriter.lastContent).isEqualTo("# 내용");
            assertThat(llmClient.lastDocumentUrl).isEqualTo(s3ContentWriter.lastUrl);
            assertThat(llmClient.lastQuery).isEmpty();
        }
    }

    @Nested
    class 생성_실패 {

        @Test
        void 노션이_401이면_커넥션을_REVOKED로_바꾸고_잡을_FAILED_처리한다() {
            // given
            notionApiClient.error = new NotionUnauthorizedException();

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.REVOKED);
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getErrorMessage()).isEqualTo("노션 연결이 해제되었습니다.");
        }

        @Test
        void 유효한_퀴즈가_하나도_없으면_잡만_FAILED가_되고_커넥션은_그대로다() {
            // given
            llmClient.commands = List.of(new QuizCommand("", ""));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getErrorMessage()).isNotBlank();
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.ACTIVE);
            assertThat(folderRepository.count()).isZero();
        }

        @Test
        void 캐시에_없는_페이지를_참조하는_잡은_FAILED가_된다() {
            // given
            QuizGenerationJob orphan = jobRepository.save(
                    QuizGenerationJob.start("member-1", connection.getId(), "unknown-page"));

            // when
            generationService.generateAsync(orphan.getId());

            // then
            assertThat(orphan.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }

        @Test
        void 실패한_페이지의_잡은_다른_잡에_영향을_주지_않는다() {
            // given
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", null, NotionObjectType.PAGE, "성공 페이지"),
                    NotionPage.of(connection.getId(), "page-2", null, NotionObjectType.PAGE, "실패 페이지")));
            QuizGenerationJob failing = jobRepository.save(
                    QuizGenerationJob.start("member-1", connection.getId(), "page-2"));
            llmClient.commands = List.of(new QuizCommand("q", "a"));
            llmClient.failOnce = true;

            // when
            generationService.generateAsync(failing.getId());
            generationService.generateAsync(job.getId());

            // then
            assertThat(failing.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
        }
    }

    static class InMemoryJobRepository implements QuizGenerationJobRepository {

        private final Map<String, QuizGenerationJob> store = new HashMap<>();
        final List<Integer> progressHistory = new ArrayList<>();

        @Override
        public QuizGenerationJob save(QuizGenerationJob job) {
            store.put(job.getId(), job);
            progressHistory.add(job.getProgress());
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
    }

    static class InMemoryFolderRepository implements QuizFolderRepository {

        private final Map<String, QuizFolder> store = new HashMap<>();

        @Override
        public QuizFolder save(QuizFolder folder) {
            store.put(folder.getId(), folder);
            return folder;
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.ofNullable(store.get(folderId));
        }

        int count() {
            return store.size();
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

    static class StubNotionApiClient implements NotionApiClient {

        String markdown = "본문";
        RuntimeException error;

        @Override
        public NotionWorkspaceInfo exchangeCode(String code) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<NotionPageNode> searchAllPages(String accessToken) {
            return List.of();
        }

        @Override
        public List<NotionPageNode> searchPagesByQuery(String accessToken, String query) {
            return List.of();
        }

        @Override
        public String fetchPageMarkdown(String accessToken, String notionPageId) {
            if (error != null) {
                throw error;
            }
            return markdown;
        }
    }

    static class FakeS3ContentWriter implements S3ContentWriter {

        String lastKey;
        String lastContent;
        String lastUrl;

        @Override
        public String upload(String key, String content, String contentType) {
            lastKey = key;
            lastContent = content;
            lastUrl = "https://test-bucket.s3.us-east-1.amazonaws.com/" + key;
            return lastUrl;
        }
    }

    static class StubLlmClient implements LlmClient {

        List<QuizCommand> commands = List.of();
        boolean failOnce;
        String lastDocumentUrl;
        String lastQuery;

        @Override
        public List<QuizCommand> generateQuizCommands(String documentUrl, String query) {
            lastDocumentUrl = documentUrl;
            lastQuery = query;
            if (failOnce) {
                failOnce = false;
                throw new RuntimeException("LLM 호출 실패");
            }
            return commands;
        }
    }
}
