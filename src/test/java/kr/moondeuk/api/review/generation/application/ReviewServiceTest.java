package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.FolderPlan;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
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

    InMemoryContentRepository contentRepository;
    InMemoryJobRepository jobRepository;
    RecordingGenerationService generationService;
    ReviewService reviewService;

    Content file1;
    Content file2;

    @BeforeEach
    void setUp() {
        contentRepository = new InMemoryContentRepository();
        jobRepository = new InMemoryJobRepository();
        generationService = new RecordingGenerationService();
        reviewService = new ReviewService(contentRepository, jobRepository, generationService,
                new FolderNamingPolicy(255, "제목 없음"));

        file1 = contentRepository.save(Content.create("file-1", "member-1", "1주차", FileType.MD, 10L, "https://s3/1.md"));
        file2 = contentRepository.save(Content.create("file-2", "member-1", "2주차", FileType.PDF, 20L, "https://s3/2.pdf"));
    }

    @Nested
    class 퀴즈_생성_시작 {

        @Test
        void 폴더마다_잡을_하나씩_만들고_비동기로_발사한다() {
            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(
                            new FolderPlan("1주차 노트", List.of(file1.getId())),
                            new FolderPlan("2주차 노트", List.of(file2.getId()))));

            // then
            assertThat(started).hasSize(2);
            assertThat(started).extracting(StartedJob::folderName)
                    .containsExactly("1주차 노트", "2주차 노트");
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
        void 폴더_이름_생략_시_파일명으로_자동_명명한다() {
            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(file1.getId()))));

            // then
            assertThat(started).hasSize(1);
            assertThat(started.get(0).folderName()).isEqualTo("1주차");
        }

        @Test
        void 파일이_여러_개면_첫_파일명_외_N개로_명명한다() {
            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));

            // then
            assertThat(started.get(0).folderName()).isEqualTo("1주차 외 1개");
        }

        @Test
        void 파일명_유래_이름은_확장자를_제거한다() {
            // given
            Content pdf = contentRepository.save(
                    Content.create("file-3", "member-1", "note.pdf", FileType.PDF, 30L, "https://s3/3.pdf"));

            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(pdf.getId()))));

            // then
            assertThat(started.get(0).folderName()).isEqualTo("note");
        }

        @Test
        void 여러_파일이어도_첫_이름의_확장자를_제거하고_외_N개를_붙인다() {
            // given
            Content pdf = contentRepository.save(
                    Content.create("file-3", "member-1", "note.pdf", FileType.PDF, 30L, "https://s3/3.pdf"));

            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(pdf.getId(), file2.getId()))));

            // then
            assertThat(started.get(0).folderName()).isEqualTo("note 외 1개");
        }

        @Test
        void 노션_유래_이름은_확장자를_제거하지_않는다() {
            // given
            Content notion = contentRepository.save(Content.createFromNotion(
                    "file-4", "member-1", "회의록.pdf", FileType.MD, 40L, "https://s3/4.md", "notion-page-1"));

            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(notion.getId()))));

            // then
            assertThat(started.get(0).folderName()).isEqualTo("회의록.pdf");
        }

        @Test
        void 지정_이름은_앞뒤_공백을_제거해_저장한다() {
            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan("  내 폴더  ", List.of(file1.getId()))));

            // then
            assertThat(started.get(0).folderName()).isEqualTo("내 폴더");
        }

        @Test
        void 없는_파일이면_ContentNotFoundException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of("unknown")))))
                    .isInstanceOf(ContentNotFoundException.class);
        }

        @Test
        void 타인의_파일이면_ContentAccessDeniedException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration(
                    "member-2", List.of(new FolderPlan(null, List.of(file1.getId())))))
                    .isInstanceOf(ContentAccessDeniedException.class);
        }

        @Test
        void folders가_비면_IllegalArgumentException을_던진다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration("member-1", List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 없는_파일이_하나라도_있으면_잡을_전혀_만들지_않는다() {
            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(file1.getId(), "ghost")))))
                    .isInstanceOf(ContentNotFoundException.class);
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
                    QuizGenerationJob.start("member-1", "1주차",
                            List.of(new QuizGenerationJob.JobFile(file1.getId(), "1주차"))));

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
        void 타인의_잡이면_ContentAccessDeniedException을_던진다() {
            // given
            QuizGenerationJob job = jobRepository.save(
                    QuizGenerationJob.start("member-1", "1주차",
                            List.of(new QuizGenerationJob.JobFile(file1.getId(), "1주차"))));

            // when & then
            assertThatThrownBy(() -> reviewService.getJob("member-2", job.getId()))
                    .isInstanceOf(ContentAccessDeniedException.class);
        }
    }

    static class RecordingGenerationService extends QuizGenerationService {

        final List<String> firedJobIds = new ArrayList<>();

        RecordingGenerationService() {
            super(null, null, null, null, null, null, null);
        }

        @Override
        public void generateAsync(String jobId) {
            firedJobIds.add(jobId);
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

        @Override
        public Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId) {
            return store.values().stream()
                    .filter(c -> memberId.equals(c.getMemberId()) && notionPageId.equals(c.getNotionPageId()))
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
