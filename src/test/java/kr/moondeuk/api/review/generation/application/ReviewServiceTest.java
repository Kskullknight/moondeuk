package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.credit.application.CreditPricing;
import kr.moondeuk.api.credit.application.CreditService.JobCharge;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.review.generation.exception.FairUseExceededException;
import kr.moondeuk.api.review.generation.exception.LlmDocumentSizeLimitExceededException;
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.FolderPlan;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;

class ReviewServiceTest {

    InMemoryContentRepository contentRepository;
    InMemoryJobRepository jobRepository;
    RecordingGenerationService generationService;
    GenerationBillingService billingService;
    private LlmInputTokenPolicy tokenPolicy;
    CreditPricing pricing;
    QuizGenerationServiceTest.RecordingAnalytics analytics;
    SimpleMeterRegistry meterRegistry;
    java.time.Clock fixedClock;
    ReviewService reviewService;

    Content file1;
    Content file2;

    @BeforeEach
    void setUp() {
        contentRepository = new InMemoryContentRepository();
        jobRepository = new InMemoryJobRepository();
        generationService = new RecordingGenerationService();
        billingService = mock(GenerationBillingService.class);
        tokenPolicy = mock(LlmInputTokenPolicy.class);
        // 운영 기본값 — 1크레딧 = 1만 토큰. measure 스텁 기본값(0)은 최소 1크레딧으로 환산된다.
        pricing = new CreditPricing(10_000);
        analytics = new QuizGenerationServiceTest.RecordingAnalytics();
        meterRegistry = new SimpleMeterRegistry();
        // 고정 클럭 — UTC 2026-09-27T20:00 = KST 2026-09-28 05:00. 사진 임시 이름의 KST 날짜 경계를 같이 검증한다.
        fixedClock = java.time.Clock.fixed(java.time.Instant.parse("2026-09-27T20:00:00Z"), java.time.ZoneOffset.UTC);
        reviewService = serviceWith(new GenerationRouter("v4", false), 50, fixedClock);

        file1 = contentRepository.save(Content.create("file-1", "member-1", "1주차", FileType.MD, 10L, "https://s3/1.md"));
        file2 = contentRepository.save(Content.create("file-2", "member-1", "2주차", FileType.PDF, 20L, "https://s3/2.pdf"));
    }

    ReviewService serviceWith(GenerationRouter router, int dailyFileLimit, java.time.Clock clock) {
        return new ReviewService(contentRepository, jobRepository, generationService,
                new FolderNamingPolicy(255, "제목 없음"), billingService, tokenPolicy, pricing,
                new FairUsePolicy(jobRepository, clock, dailyFileLimit), router, analytics, meterRegistry, clock);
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

        // DEV-567 — 이미지(스캔 PDF) 소스는 서버가 사진 임시 이름을 짓는다. 클라는 이름을 보내지 않는다.
        // 날짜는 KST — 고정 클럭 2026-09-27T20:00Z 는 KST 로 09-28 이다.
        @Test
        void 이미지_소스가_이름을_생략하면_사진_임시_이름으로_자동_명명한다() {
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(file1.getId()), GenerationSource.IMAGE)));

            assertThat(started.get(0).folderName()).isEqualTo("09/28 사진 문제집");
            assertThat(jobRepository.findById(started.get(0).jobId()).orElseThrow().isAutoNamed()).isTrue();
        }

        @Test
        void 이미지_소스도_이름을_지정하면_그_이름을_쓰고_USER다() {
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan("내 사진첩", List.of(file1.getId()), GenerationSource.IMAGE)));

            assertThat(started.get(0).folderName()).isEqualTo("내 사진첩");
            assertThat(jobRepository.findById(started.get(0).jobId()).orElseThrow().isAutoNamed()).isFalse();
        }

        // DEV-567 — 이름 출처를 잡에 남긴다. 사용자 지정 이름은 AI 제목으로 덮어쓰지 않기 위해서다.
        @Test
        void 지정_이름_잡은_이름_출처가_USER다() {
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan("내 폴더", List.of(file1.getId()))));

            assertThat(jobRepository.findById(started.get(0).jobId()).orElseThrow().isAutoNamed()).isFalse();
        }

        @Test
        void 이름_생략_잡은_이름_출처가_AUTO다() {
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(file1.getId()))));

            assertThat(jobRepository.findById(started.get(0).jobId()).orElseThrow().isAutoNamed()).isTrue();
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

        @Test
        void 크레딧_부족이면_잡을_만들지_않는다() {
            doThrow(new kr.moondeuk.api.credit.exception.InsufficientCreditException(0, 2))
                    .when(billingService).charge(eq("member-1"), anyList());

            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId())))))
                    .isInstanceOf(kr.moondeuk.api.credit.exception.InsufficientCreditException.class);

            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        @Test
        void 과금은_저장될_잡의_ID와_크레딧_합으로_잡별로_청구된다() {
            // when — 2폴더(2파일 + 1파일), 측정 스텁 기본값(0토큰)은 파일당 최소 1크레딧
            List<StartedJob> started = reviewService.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file1.getId(), file2.getId())),
                    new FolderPlan(null, List.of(file1.getId()))));

            // then — 원장이 잡 ID를 키로 쓰므로 과금의 잡 ID는 실제 저장된 잡 ID와 같아야 한다
            assertThat(chargedJobs()).containsExactly(
                    new JobCharge(started.get(0).jobId(), 2),
                    new JobCharge(started.get(1).jobId(), 1));
        }

        // 2026-10 개편 — 파일당 1크레딧이 아니라 ⌈토큰÷1만⌉크레딧을 합산 차감한다.
        @Test
        void 과금은_파일별_토큰에_비례한_크레딧_합이다() {
            // given — 파일1은 5천 토큰(1크레딧), 파일2는 2만 토큰(2크레딧)
            when(tokenPolicy.measure(argThat(c -> c != null && c.getId().equals(file1.getId())))).thenReturn(5_000);
            when(tokenPolicy.measure(argThat(c -> c != null && c.getId().equals(file2.getId())))).thenReturn(20_000);

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));

            // then — 잡 청구는 1+2=3크레딧, 파일별 차감량은 잡 파일에 스냅샷된다(정산 환불이 이 값을 쓴다)
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 3));
            QuizGenerationJob saved = jobRepository.findById(started.get(0).jobId()).orElseThrow();
            assertThat(saved.getFiles()).extracting(QuizGenerationJob.JobFile::getCredits).containsExactly(1, 2);
            assertThat(saved.totalCredits()).isEqualTo(3);
        }

        @Test
        void 과금_후_잡_저장_실패_시_그_잡의_과금을_취소하고_예외를_재전파한다() {
            // given — 잡 저장 실패 시뮬레이션
            jobRepository.failOnSave = true;

            // when & then — 예외 재전파
            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId())))))
                    .isInstanceOf(RuntimeException.class);

            JobCharge charged = chargedJobs().getFirst();
            verify(billingService).cancelCharge("member-1", charged.jobId(), 1);
        }

        @Test
        void 일부_폴더_커밋_후_실패_시_cancelCharge는_미커밋_잡만_취소한다() {
            // given — 3파일 요청(폴더1=2파일 커밋, 폴더2=1파일 저장 실패)
            jobRepository.failAfterSaves = 1; // 첫 폴더는 커밋, 둘째 폴더 저장에서 실패

            assertThatThrownBy(() -> reviewService.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file1.getId(), file2.getId())),
                    new FolderPlan(null, List.of(file1.getId())))))
                    .isInstanceOf(RuntimeException.class);

            // 커밋된 잡(2파일)은 복구 정산(job:{id} 멱등)이 환불하므로, 여기서는 미커밋 잡(1파일)만 취소한다.
            List<JobCharge> charged = chargedJobs();
            verify(billingService).cancelCharge("member-1", charged.get(1).jobId(), 1);
            verify(billingService, never()).cancelCharge(eq("member-1"), eq(charged.get(0).jobId()), anyInt());
            assertThat(jobRepository.count()).isEqualTo(1); // 커밋된 잡은 남아 복구 대상이 된다
        }

        @Test
        void cluster_모드에서도_모든_파일의_토큰을_재고_바이트_가드는_WHOLE_FILE_파일에만_건다() {
            ReviewService clusterMode = serviceWith(new GenerationRouter("cluster", false), 50, fixedClock);
            Content docx = contentRepository.save(Content.create("file-3", "member-1", "3주차", FileType.DOCX, 30L,
                    "https://s3/3.docx"));

            clusterMode.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId(), docx.getId()))));

            verify(tokenPolicy).measure(file1);   // md → CLUSTER 지만 토큰 측정은 그대로
            verify(tokenPolicy).measure(file2);   // pdf → PDF_SLICES 지만 토큰 측정은 그대로
            verify(tokenPolicy).measure(docx);    // docx → WHOLE_FILE
            verify(tokenPolicy).checkDocumentBytes(docx);          // 바이트 가드는 WHOLE_FILE 파일에만
            verify(tokenPolicy, never()).checkDocumentBytes(file1);
        }
    }

    @Nested
    class 입력_토큰_측정 {

        @Test
        void 파일마다_한_번씩_요청_순서대로_측정한다() {
            // when
            reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));

            // then
            ArgumentCaptor<Content> measured = ArgumentCaptor.forClass(Content.class);
            verify(tokenPolicy, times(2)).measure(measured.capture());
            assertThat(measured.getAllValues()).extracting(Content::getId)
                    .containsExactly(file1.getId(), file2.getId());
        }

        @Test
        void 같은_파일이_여러_폴더에_있어도_측정은_한_번이다() {
            // when
            reviewService.startGeneration("member-1", List.of(
                    new FolderPlan("A", List.of(file1.getId())),
                    new FolderPlan("B", List.of(file1.getId()))));

            // then
            verify(tokenPolicy, times(1)).measure(any(Content.class));
        }
    }

    // 2026-10 개편 — 토큰 상한 철폐 후 유일한 생성량 가드. 측정(외부 CountTokens 호출)보다 먼저 검사한다.
    @Nested
    class 일일_공정사용 {

        @Test
        void 한도를_넘으면_측정_전에_과금도_잡도_없이_요청_전체를_거부한다() {
            // given — 한도 2인 정책에 3파일 요청
            ReviewService limited = serviceWith(new GenerationRouter("v4", false), 2, fixedClock);
            Content file3 = contentRepository.save(
                    Content.create("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md"));

            // when & then
            assertThatThrownBy(() -> limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId(), file3.getId())))))
                    .isInstanceOfSatisfying(FairUseExceededException.class, e -> {
                        assertThat(e.limit()).isEqualTo(2);
                        assertThat(e.used()).isZero();
                        assertThat(e.requested()).isEqualTo(3);
                    });
            // 남용 요청이 외부 호출 비용을 만들지 않는다 — 측정 호출 전에 거절된다
            verify(tokenPolicy, never()).measure(any(Content.class));
            verify(billingService, never()).charge(anyString(), anyList());
            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        @Test
        void 금일_사용분과_합쳐_한도를_넘으면_거부한다() {
            // given — 한도 3, 오늘 이미 2파일 잡을 시작했다
            ReviewService limited = serviceWith(new GenerationRouter("v4", false), 3, fixedClock);
            limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));

            // when & then — 2(사용) + 2(요청) > 3
            assertThatThrownBy(() -> limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId())))))
                    .isInstanceOfSatisfying(FairUseExceededException.class, e -> {
                        assertThat(e.limit()).isEqualTo(3);
                        assertThat(e.used()).isEqualTo(2);
                        assertThat(e.requested()).isEqualTo(2);
                    });
        }

        @Test
        void 한도_이내면_통과한다() {
            // given — 한도 3에 딱 맞는 3파일 요청
            ReviewService limited = serviceWith(new GenerationRouter("v4", false), 3, fixedClock);
            Content file3 = contentRepository.save(
                    Content.create("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md"));

            // when
            List<StartedJob> started = limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId(), file3.getId()))));

            // then
            assertThat(started).hasSize(1);
        }
    }

    // 요청 시점 거절(400·502)은 잡이 없어 잡 경로 계측을 타지 않는다 — 거절도 PostHog·카운터에 남겨야
    // "생성 시도했다가 튕긴 사용자"가 관측에서 증발하지 않는다. reason은 API 응답 code의 소문자.
    @Nested
    class 생성_요청_거절_계측 {

        private void assertRejectionRecorded(String reason) {
            assertThat(analytics.events).containsExactly("quiz_generation_failed");
            assertThat(analytics.lastReason).isEqualTo(reason);
            assertThat(meterRegistry.counter("quiz.generation.failed",
                    "stage", "request", "reason", reason).count()).isEqualTo(1.0);
        }

        @Test
        void 문서_바이트_초과_거절은_source_size_exceeded_사유로_남는다() {
            doThrow(new LlmDocumentSizeLimitExceededException(file1.getId(), 5_000_000L, 4_500_000L))
                    .when(tokenPolicy).checkDocumentBytes(any());

            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId())))))
                    .isInstanceOf(LlmDocumentSizeLimitExceededException.class);

            assertRejectionRecorded("source_size_exceeded");
        }

        @Test
        void 파일_해석_실패_거절은_source_parse_failed_사유로_남는다() {
            doThrow(new SourceParseException(file1.getId(), "1주차", new RuntimeException("깨진 파일")))
                    .when(tokenPolicy).measure(any());

            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId())))))
                    .isInstanceOf(SourceParseException.class);

            assertRejectionRecorded("source_parse_failed");
        }

        @Test
        void 토큰_계산_실패_거절은_token_count_failed_사유로_남는다() {
            doThrow(new TokenCountException(TokenCountException.FailureType.PROVIDER_FAILURE, "provider 실패"))
                    .when(tokenPolicy).measure(any());

            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId())))))
                    .isInstanceOf(TokenCountException.class);

            assertRejectionRecorded("token_count_failed");
        }

        @Test
        void 콘텐츠_없음이나_권한_거절은_생성_실패로_계측하지_않는다() {
            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of("ghost-file")))))
                    .isInstanceOf(ContentNotFoundException.class);

            assertThat(analytics.events).isEmpty();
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

    // 과금 호출에 실린 잡별 청구 내역
    @SuppressWarnings("unchecked")
    private List<JobCharge> chargedJobs() {
        ArgumentCaptor<List<JobCharge>> captor = ArgumentCaptor.forClass(List.class);
        verify(billingService).charge(eq("member-1"), captor.capture());
        return captor.getValue();
    }

    static class RecordingGenerationService extends QuizGenerationService {

        final List<String> firedJobIds = new ArrayList<>();

        RecordingGenerationService() {
            // 16번째 인자(MeterRegistry)는 생성자에서 게이지를 등록하므로 null 이면 안 된다 (quiz.generation.jobs.active)
            super(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                    new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null, null, null, null, null);
        }

        @Override
        public void generateAsync(String jobId) {
            firedJobIds.add(jobId);
        }
    }

    static class InMemoryContentRepository implements ContentRepository {

        private final Map<String, Content> store = new HashMap<>();

        // 컬럼 하나만 바꾸는 UPDATE 를 흉내 낸다 — 다른 필드는 그대로 둔다
        public void updateLlmInputTokens(String fileId, int llmInputTokens) {
            Content c = store.get(fileId);
            if (c != null) {
                store.put(fileId, Content.reconstitute(c.getId(), c.getMemberId(), c.getName(), c.getFileType(),
                        c.getFileSize(), c.getUrl(), c.getCreatedAt(), c.getNotionPageId(), llmInputTokens));
            }
        }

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

        @Override
        public List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType) {
            return store.values().stream()
                    .filter(c -> memberId.equals(c.getMemberId()) && fileType == c.getFileType())
                    .toList();
        }
    }

    static class InMemoryJobRepository implements QuizGenerationJobRepository {

        private final Map<String, QuizGenerationJob> store = new HashMap<>();
        // 잡 저장 실패 시뮬레이션용 — 잡 생성 실패 보상 테스트에서 사용
        boolean failOnSave = false;
        // N건 커밋(성공) 후 다음 save에서 실패 — 부분 커밋 재현용(기본: 실패 없음)
        int failAfterSaves = Integer.MAX_VALUE;
        private int savedCount = 0;

        @Override
        public QuizGenerationJob save(QuizGenerationJob job) {
            if (failOnSave || savedCount >= failAfterSaves) {
                throw new RuntimeException("DB 저장 실패 시뮬레이션");
            }
            savedCount++;
            store.put(job.getId(), job);
            return job;
        }

        @Override
        public Optional<QuizGenerationJob> findById(String jobId) {
            return Optional.ofNullable(store.get(jobId));
        }

        // 일일 공정사용 집계 — 테스트는 저장된 모든 잡이 오늘 시작됐다고 본다(스토어가 테스트마다 비워진다)
        @Override
        public int countFilesStartedSince(String memberId, java.time.Instant since) {
            return store.values().stream()
                    .filter(job -> job.getMemberId().equals(memberId))
                    .mapToInt(job -> job.getFiles().size())
                    .sum();
        }

        @Override
        public List<QuizGenerationJob> findAllUnfinished() {
            return store.values().stream()
                    .filter(QuizGenerationJob::isUnfinished)
                    .toList();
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
