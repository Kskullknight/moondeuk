package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class QuizGenerationServiceTest {

    InMemoryJobRepository jobRepository;
    InMemoryFolderRepository folderRepository;
    InMemoryContentRepository contentRepository;
    StubLlmClient llmClient;
    InMemoryReviewCardRepository reviewCardRepository;
    QuizGenerationService generationService;

    Content content;
    QuizGenerationJob job;

    @BeforeEach
    void setUp() {
        jobRepository = new InMemoryJobRepository();
        folderRepository = new InMemoryFolderRepository();
        contentRepository = new InMemoryContentRepository();
        llmClient = new StubLlmClient();
        reviewCardRepository = new InMemoryReviewCardRepository();
        generationService = new QuizGenerationService(
                jobRepository, folderRepository, contentRepository, llmClient,
                new ReviewCardService(reviewCardRepository));

        content = contentRepository.save(Content.create(
                "file-1", "member-1", "공부 노트", FileType.MD, 42L,
                "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/uuid.md"));
        job = jobRepository.save(
                QuizGenerationJob.start("member-1", SourceType.FILE, content.getId()));
    }

    @Nested
    class 생성_성공 {

        @Test
        void 파일을_로드해_LLM을_거쳐_폴더를_만들고_잡이_SUCCEEDED가_된다() {
            // given
            llmClient.commands = List.of(new QuizCommand("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(job.getProgress()).isEqualTo(100);
            QuizFolder folder = folderRepository.findById(job.getFolderId()).orElseThrow();
            assertThat(folder.getMemberId()).isEqualTo("member-1");
            assertThat(folder.getSourceType()).isEqualTo(SourceType.FILE);
            assertThat(folder.getFileId()).isEqualTo(content.getId());
            assertThat(folder.getName()).isEqualTo("공부 노트");
            assertThat(folder.getQuizzes()).hasSize(1);
            // 피처 1: 생성된 퀴즈마다 복습 카드가 붙는다 (생성 즉시 due)
            String quizId = folder.getQuizzes().get(0).getId();
            assertThat(reviewCardRepository.findByQuizId(quizId)).isPresent();
            assertThat(reviewCardRepository.findByQuizId(quizId).orElseThrow().getDueAt()).isNotNull();
        }

        @Test
        void 진행률이_30_80을_거쳐_100으로_기록된다() {
            // given
            llmClient.commands = List.of(new QuizCommand("q", "a"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(jobRepository.progressHistory).containsSubsequence(30, 80, 100);
        }

        @Test
        void 파일의_S3_URL과_빈_query로_LLM을_부른다() {
            // given
            llmClient.commands = List.of(new QuizCommand("q", "a"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(llmClient.lastDocumentUrl).isEqualTo(content.getUrl());
            assertThat(llmClient.lastQuery).isEmpty();
        }
    }

    @Nested
    class 생성_실패 {

        @Test
        void 존재하지_않는_파일을_참조하는_잡은_FAILED가_된다() {
            // given
            QuizGenerationJob orphan = jobRepository.save(
                    QuizGenerationJob.start("member-1", SourceType.FILE, "unknown-file"));

            // when
            generationService.generateAsync(orphan.getId());

            // then
            assertThat(orphan.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }

        @Test
        void 유효한_퀴즈가_하나도_없으면_잡만_FAILED가_되고_폴더는_만들어지지_않는다() {
            // given
            llmClient.commands = List.of(new QuizCommand("", ""));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getErrorMessage()).isNotBlank();
            assertThat(folderRepository.count()).isZero();
        }

        @Test
        void 실패한_잡은_다른_잡에_영향을_주지_않는다() {
            // given
            Content other = contentRepository.save(Content.create(
                    "file-2", "member-1", "두번째", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/other.md"));
            QuizGenerationJob failing = jobRepository.save(
                    QuizGenerationJob.start("member-1", SourceType.FILE, other.getId()));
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
        public void delete(QuizFolder folder) {
            store.remove(folder.getId());
        }

        @Override
        public java.util.List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(folder -> folder.isOwnedBy(memberId))
                    .toList();
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.ofNullable(store.get(folderId));
        }

        int count() {
            return store.size();
        }
    }

    static class InMemoryContentRepository implements ContentRepository {

        private final Map<String, Content> store = new HashMap<>();

        @Override
        public Content save(Content content) {
            store.put(content.getId(), content);
            return content;
        }

        @Override
        public Optional<Content> findById(String id) {
            return Optional.ofNullable(store.get(id));
        }
    }

    static class InMemoryReviewCardRepository implements kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository {

        private final Map<String, kr.moondeuk.api.review.reviewcard.domain.ReviewCard> store = new HashMap<>();

        @Override
        public kr.moondeuk.api.review.reviewcard.domain.ReviewCard save(kr.moondeuk.api.review.reviewcard.domain.ReviewCard card) {
            store.put(card.getQuizId(), card);
            return card;
        }

        @Override
        public Optional<kr.moondeuk.api.review.reviewcard.domain.ReviewCard> findByQuizId(String quizId) {
            return Optional.ofNullable(store.get(quizId));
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
