package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.transaction.PlatformTransactionManager;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.review.generation.application.FolderTitleGenerator;
import kr.moondeuk.api.review.generation.domain.FolderNameOrigin;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
import kr.moondeuk.api.review.generation.queue.repository.QueueJobRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.GeneratingFolderRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.application.FolderReportTracker;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.support.AbstractPersistenceTest;

// 잡 마무리(DEV-694) — 모든 파일이 끝나면 잡을 한 번만 종결한다. 이긴 쪽만 정산·완료 사건·푸시·분석 이벤트를 낸다.
// 성공: 실패 파일 소스를 빼고(이미지 자동 명명이면 AI 제목) 생성 중 표식을 푼다. 전부 실패: 폴더를 지우고 전액 환불.
class JobCompletionTest extends AbstractPersistenceTest {

    @Autowired
    QueueJobRepository queueJobs;

    @Autowired
    QuizGenerationJobRepository jobRepository;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    GeneratingFolderRepository generatingFolders;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    TestEntityManager em;

    final FolderTitleGenerator titleGenerator = mock(FolderTitleGenerator.class);
    final GenerationBillingService billing = mock(GenerationBillingService.class);
    final PostHogAnalytics analytics = mock(PostHogAnalytics.class);
    final PushRescheduler push = mock(PushRescheduler.class);
    final FolderReportTracker tracker = mock(FolderReportTracker.class);
    final List<Object> events = new ArrayList<>();
    JobCompletion completion;

    @BeforeEach
    void setUp() {
        completion = new JobCompletion(queueJobs, jobRepository, folderRepository, generatingFolders, titleGenerator,
                billing, analytics, push, tracker, events::add, new SimpleMeterRegistry(), transactionManager);
    }

    private QuizGenerationJob runningJob(GenerationSource source, FolderNameOrigin origin) {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차", List.of(
                new QuizGenerationJob.JobFile("file-1", "a.pdf", 3), new QuizGenerationJob.JobFile("file-2", "b.pdf", 2)),
                source, origin);
        job.useQueuePipeline();
        job.run();
        QuizFolder folder = QuizFolder.createEmpty("member-1", "1주차", List.of(
                new QuizFolderSource("file-1", SourceType.FILE), new QuizFolderSource("file-2", SourceType.FILE)),
                job.getId());
        folderRepository.save(folder);
        job.attachFolder(folder.getId());
        jobRepository.save(job);
        em.flush();
        em.clear();
        return job;
    }

    private void publishOneQuiz(QuizGenerationJob job) {
        QuizCommand command = new QuizCommand("세포란?", "생명의 단위", List.of("생명의 단위", "원자", "분자"))
                .withSource("file-1", "a.pdf", SourceType.FILE);
        generatingFolders.appendQuizzes(job.getFolderId(),
                List.of(QuizFolder.draftToQuiz(command, job.getFolderId(), Instant.now())));
    }

    private QuizGenerationJob reload(String jobId) {
        em.flush();
        em.clear();
        return jobRepository.findById(jobId).orElseThrow();
    }

    @Nested
    class 아직_남은_파일 {

        @Test
        void 끝나지_않은_파일이_있으면_아무것도_하지_않는다() {
            // given
            QuizGenerationJob job = runningJob(GenerationSource.FILE, FolderNameOrigin.USER);
            queueJobs.markFileSucceeded(job.getId(), "file-1");

            // when
            completion.complete(job.getId());

            // then
            assertThat(reload(job.getId()).getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
            verify(billing, never()).settle(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt());
            assertThat(events).isEmpty();
        }
    }

    @Nested
    class 성공 {

        @Test
        void 실패_파일_소스를_빼고_생성_중을_풀며_실패분만_환불하고_사건을_한_번_낸다() {
            // given
            QuizGenerationJob job = runningJob(GenerationSource.FILE, FolderNameOrigin.USER);
            publishOneQuiz(job);
            queueJobs.markFileSucceeded(job.getId(), "file-1");
            queueJobs.markFileFailed(job.getId(), "file-2", QuizGenerationFailureCode.TRANSCRIPTION_EMPTY, "빈 전사");

            // when
            completion.complete(job.getId());
            completion.complete(job.getId());

            // then
            QuizGenerationJob found = reload(job.getId());
            assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(found.getProgress()).isEqualTo(100);
            assertThat(found.getFolderId()).isEqualTo(job.getFolderId());
            QuizFolder folder = folderRepository.findById(job.getFolderId()).orElseThrow();
            assertThat(folder.isGenerating()).isFalse();
            assertThat(folder.getSources()).extracting(QuizFolderSource::fileId).containsExactly("file-1");
            verify(billing, times(1)).settle("member-1", job.getId(), 2);
            verify(push, times(1)).scheduleImmediate("member-1");
            verify(analytics, times(1)).quizGenerationCompleted(eq("member-1"), eq(1),
                    org.mockito.ArgumentMatchers.anyDouble(), eq("file"));
            assertThat(events).singleElement().isEqualTo(new QuizGenerationSucceededEvent(job.getId(), "member-1",
                    job.getFolderId(), "1주차", kr.moondeuk.api.review.generation.domain.QuizGenerationMode.GENERATE));
            verify(titleGenerator, never()).generate(anyString(), anyList());
        }

        @Test
        void 생성_중_표식을_푼_뒤_이긴_쪽만_폴더의_회독_완료를_한_번_판정한다() {
            // given — 생성 중엔 채점이 판정을 건너뛰었다(DEV-698)
            QuizGenerationJob job = runningJob(GenerationSource.FILE, FolderNameOrigin.USER);
            publishOneQuiz(job);
            queueJobs.markFileSucceeded(job.getId(), "file-1");
            queueJobs.markFileSucceeded(job.getId(), "file-2");

            // when
            completion.complete(job.getId());
            completion.complete(job.getId());

            // then
            verify(tracker, times(1)).trackFolder(job.getFolderId());
        }

        @Test
        void 회독_판정이_실패해도_잡_성공_처리는_끝까지_간다() {
            // given
            QuizGenerationJob job = runningJob(GenerationSource.FILE, FolderNameOrigin.USER);
            publishOneQuiz(job);
            queueJobs.markFileSucceeded(job.getId(), "file-1");
            queueJobs.markFileSucceeded(job.getId(), "file-2");
            doThrow(new IllegalStateException("판정 실패")).when(tracker).trackFolder(anyString());

            // when
            completion.complete(job.getId());

            // then
            assertThat(reload(job.getId()).getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(events).hasSize(1);
            verify(push).scheduleImmediate("member-1");
            verify(billing).settle("member-1", job.getId(), 0);
        }

        @Test
        void 이미지_자동_명명이면_AI_제목으로_폴더와_잡_이름을_바꾼다() {
            // given
            QuizGenerationJob job = runningJob(GenerationSource.IMAGE, FolderNameOrigin.AUTO);
            publishOneQuiz(job);
            queueJobs.markFileSucceeded(job.getId(), "file-1");
            queueJobs.markFileSucceeded(job.getId(), "file-2");
            when(titleGenerator.generate(eq("1주차"), anyList())).thenReturn("세포 생물학");

            // when
            completion.complete(job.getId());

            // then
            assertThat(reload(job.getId()).getFolderName()).isEqualTo("세포 생물학");
            assertThat(folderRepository.findById(job.getFolderId()).orElseThrow().getName()).isEqualTo("세포 생물학");
            verify(billing).settle("member-1", job.getId(), 0);
        }
    }

    @Nested
    class 전부_실패 {

        @Test
        void 폴더를_지우고_파일_사유로_잡을_실패시키며_전액_환불한다() {
            // given
            QuizGenerationJob job = runningJob(GenerationSource.FILE, FolderNameOrigin.USER);
            queueJobs.markFileFailed(job.getId(), "file-1", QuizGenerationFailureCode.TRANSCRIPTION_EMPTY, "빈 전사");
            queueJobs.markFileFailed(job.getId(), "file-2", QuizGenerationFailureCode.TRANSCRIPTION_EMPTY, "빈 전사");

            // when
            completion.complete(job.getId());
            completion.complete(job.getId());

            // then
            QuizGenerationJob found = reload(job.getId());
            assertThat(found.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(found.getFailureCode()).isEqualTo(QuizGenerationFailureCode.TRANSCRIPTION_EMPTY);
            assertThat(found.getErrorMessage()).isEqualTo("빈 전사");
            assertThat(found.getFolderId()).isNull();
            assertThat(folderRepository.findById(job.getFolderId())).isEmpty();
            verify(billing, times(1)).settle("member-1", job.getId(), 5);
            verify(analytics, times(1)).quizGenerationFailed("member-1", "transcription_empty");
            assertThat(events).isEmpty();
            verify(tracker, never()).trackFolder(anyString());
        }
    }
}
