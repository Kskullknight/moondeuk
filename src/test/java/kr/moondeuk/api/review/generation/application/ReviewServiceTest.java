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
import kr.moondeuk.api.review.generation.exception.SourceParseException;
import kr.moondeuk.api.review.generation.exception.TokenCountException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.FolderPlan;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.FolderNameOrigin;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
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
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.atLeast;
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
    CreditPricing pricing;
    LlmInputTokenPolicy tokenPolicy;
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
        // 운영 기본값 — 1크레딧 = 1만 토큰. fixture 기본 토큰(1천)은 최소 1크레딧으로 환산된다.
        pricing = new CreditPricing(10_000);
        // 저장 토큰이 없는 파일만 생성 요청 때 잰다 — 측정 테스트가 개별 스텁한다.
        tokenPolicy = mock(LlmInputTokenPolicy.class);
        analytics = new QuizGenerationServiceTest.RecordingAnalytics();
        meterRegistry = new SimpleMeterRegistry();
        // 고정 클럭 — UTC 2026-09-27T20:00 = KST 2026-09-28 05:00. 사진 임시 이름의 KST 날짜 경계를 같이 검증한다.
        fixedClock = java.time.Clock.fixed(java.time.Instant.parse("2026-09-27T20:00:00Z"), java.time.ZoneOffset.UTC);
        reviewService = serviceWith(50, fixedClock);

        file1 = contentRepository.save(stored("file-1", "member-1", "1주차", FileType.MD, 10L, "https://s3/1.md", 1_000));
        file2 = contentRepository.save(stored("file-2", "member-1", "2주차", FileType.PDF, 20L, "https://s3/2.pdf", 1_000));
    }

    ReviewService serviceWith(int dailyFileLimit, java.time.Clock clock) {
        return serviceWith(dailyFileLimit, clock, List.of());
    }

    ReviewService serviceWith(int dailyFileLimit, java.time.Clock clock, List<QuizGenerationHook> hooks) {
        return new ReviewService(contentRepository, jobRepository, generationService,
                new FolderNamingPolicy(255, "제목 없음"), billingService, pricing, tokenPolicy,
                new FairUsePolicy(jobRepository, clock, dailyFileLimit), analytics, meterRegistry, clock, hooks);
    }

    // 지정한 잡을 리그 문제집 잡으로 보는 훅(리그 v3 LeagueGenerationHook 대역)
    static QuizGenerationHook leagueHookFor(java.util.Set<String> leagueJobIds) {
        return new QuizGenerationHook() {
            @Override
            public kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose folderPurpose(String jobId) {
                return leagueJobIds.contains(jobId) ? kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose.LEAGUE
                        : kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose.NORMAL;
            }

            @Override
            public void onSucceeded(String jobId, String folderId) {
            }

            @Override
            public void onFailed(String jobId) {
            }
        };
    }

    // 업로드(complete·노션 가져오기) 때 토큰이 재어 저장된 파일(DEV-645) — 생성 요청은 이 값으로만 과금한다.
    static Content stored(String id, String memberId, String name, FileType fileType, long fileSize, String url,
                          int llmInputTokens) {
        return Content.reconstitute(id, memberId, name, fileType, fileSize, url,
                java.time.Instant.parse("2026-10-20T00:00:00Z"), null, llmInputTokens);
    }

    // 리그 v3 — 사용자 리그가 잡 발사 전에 잡 ID 로 자기 기록을 남기는 지점
    @Nested
    class 발사_전_콜백 {

        @Test
        void 잡_저장_뒤_발사_전에_시작된_잡을_넘겨_부른다() {
            // given
            List<String> seenAtCallback = new ArrayList<>();
            List<String> firedAtCallback = new ArrayList<>();

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan("리그", List.of(file1.getId()))), jobs -> {
                        jobs.forEach(job -> seenAtCallback.add(job.jobId()));
                        // 콜백 시점엔 잡이 저장돼 있고 아직 발사되지 않았다
                        assertThat(jobRepository.findById(jobs.getFirst().jobId())).isPresent();
                        firedAtCallback.addAll(generationService.firedJobIds);
                    });

            // then
            assertThat(seenAtCallback).containsExactly(started.getFirst().jobId());
            assertThat(firedAtCallback).isEmpty();
            assertThat(generationService.firedJobIds).containsExactly(started.getFirst().jobId());
        }

        // 리그 개설은 자기 잡이 있어야 리그를 기록한다 — 같은 파일의 진행 중 일반 잡이 있어도 중복으로 보지 않는다
        @Test
        void 같은_파일의_진행_중_잡이_있어도_새_잡을_만들고_콜백을_부른다() {
            // given — 같은 파일로 일반 생성이 진행 중
            List<StartedJob> normal = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));
            List<String> seenAtCallback = new ArrayList<>();

            // when
            List<StartedJob> league = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan("리그", List.of(file1.getId()))),
                    jobs -> jobs.forEach(job -> seenAtCallback.add(job.jobId())));

            // then
            assertThat(league.getFirst().jobId()).isNotEqualTo(normal.getFirst().jobId());
            assertThat(seenAtCallback).containsExactly(league.getFirst().jobId());
            assertThat(jobRepository.count()).isEqualTo(2);
            assertThat(generationService.firedJobIds).containsExactly(normal.getFirst().jobId(), league.getFirst().jobId());
        }

        @Test
        void 콜백이_실패하면_잡을_발사하지_않고_실패로_닫아_전액_환불한다() {
            // given
            RuntimeException boom = new IllegalStateException("리그 저장 실패");
            List<String> jobIds = new ArrayList<>();

            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan("리그", List.of(file1.getId()))), jobs -> {
                        jobIds.add(jobs.getFirst().jobId());
                        throw boom;
                    })).isSameAs(boom);
            assertThat(generationService.firedJobIds).isEmpty();
            QuizGenerationJob job = jobRepository.findById(jobIds.getFirst()).orElseThrow();
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            verify(billingService).settle("member-1", job.getId(), job.totalCredits());
        }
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
                    stored("file-3", "member-1", "note.pdf", FileType.PDF, 30L, "https://s3/3.pdf", 1_000));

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
                    stored("file-3", "member-1", "note.pdf", FileType.PDF, 30L, "https://s3/3.pdf", 1_000));

            // when
            List<StartedJob> started = reviewService.startGeneration(
                    "member-1", List.of(new FolderPlan(null, List.of(pdf.getId(), file2.getId()))));

            // then
            assertThat(started.get(0).folderName()).isEqualTo("note 외 1개");
        }

        @Test
        void 노션_유래_이름은_확장자를_제거하지_않는다() {
            // given
            Content notion = contentRepository.save(Content.reconstitute(
                    "file-4", "member-1", "회의록.pdf", FileType.MD, 40L, "https://s3/4.md",
                    java.time.Instant.parse("2026-10-20T00:00:00Z"), "notion-page-1", 1_000));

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
            // when — 2폴더(2파일 + 1파일), fixture 기본 토큰(1천)은 파일당 최소 1크레딧
            List<StartedJob> started = reviewService.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file1.getId(), file2.getId())),
                    new FolderPlan(null, List.of(file1.getId()))));

            // then — 원장이 잡 ID를 키로 쓰므로 과금의 잡 ID는 실제 저장된 잡 ID와 같아야 한다
            assertThat(chargedJobs()).containsExactly(
                    new JobCharge(started.get(0).jobId(), 2),
                    new JobCharge(started.get(1).jobId(), 1));
        }

        // 2026-10 개편 — 파일당 1크레딧이 아니라 ⌈토큰÷1만⌉크레딧을 합산 차감한다.
        // DEV-645 — 토큰은 업로드 때 저장된 값을 쓴다(저장값이 있으면 생성 요청에선 재지 않는다) — 앱이 안내한 크레딧과 같아야 한다.
        @Test
        void 과금은_업로드_때_저장된_파일별_토큰에_비례한_크레딧_합이다() {
            // given — 5천 토큰(1크레딧), 2만 토큰(2크레딧)이 저장된 파일
            Content small = contentRepository.save(
                    stored("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md", 5_000));
            Content large = contentRepository.save(
                    stored("file-4", "member-1", "4주차", FileType.PDF, 40L, "https://s3/4.pdf", 20_000));

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(small.getId(), large.getId()))));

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
    }

    // 2.0 호환 — 업로드 때 토큰이 저장되지 않은 파일(배포 전 업로드 등)은 거부하지 않고 생성 요청 때 잰다.
    // measure 가 DB 저장까지 책임지므로 여기선 반환값으로 차감하는지만 본다. 저장값이 있으면 절대 다시 재지 않는다.
    @Nested
    class 저장_토큰_없으면_요청_때_측정 {

        Content unmeasured;

        @BeforeEach
        void setUpUnmeasured() {
            // 토큰 저장값이 없는 파일
            unmeasured = contentRepository.save(
                    Content.create("file-3", "member-1", "옛 노트", FileType.PDF, 30L, "https://s3/3.pdf"));
        }

        private Content withId(String id) {
            return argThat(c -> c != null && id.equals(c.getId()));
        }

        // 불변식 B-1
        @Test
        void 저장값_없는_파일은_측정한_토큰의_환산값으로_차감한다() {
            // given — 2만5천 토큰 = ⌈2.5⌉ = 3크레딧
            when(tokenPolicy.measure(any())).thenReturn(25_000);

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId()))));

            // then — 청구액과 잡 파일 스냅샷(환불 근거)이 모두 잰 값의 환산값이다
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 3));
            QuizGenerationJob saved = jobRepository.findById(started.get(0).jobId()).orElseThrow();
            assertThat(saved.getFiles()).extracting(QuizGenerationJob.JobFile::getCredits).containsExactly(3);
            assertThat(generationService.firedJobIds).containsExactly(started.get(0).jobId());
        }

        // 불변식 B-1 — 소량 토큰도 최소 1크레딧(기존 환산 규칙과 같아야 한다)
        @Test
        void 측정값이_작아도_저장값과_같은_규칙으로_환산한다() {
            when(tokenPolicy.measure(any())).thenReturn(1_000);

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId()))));

            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
        }

        // 불변식 B-3
        @Test
        void 저장값이_있는_파일은_측정하지_않고_저장값으로_차감한다() {
            // given — 잘못 재면 차감액이 달라지도록 터무니없는 측정값을 스텁한다
            when(tokenPolicy.measure(any())).thenReturn(990_000);

            // when — file1 은 1천 토큰 저장
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            // then
            verify(tokenPolicy, never()).measure(any());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
        }

        // 불변식 B-1·B-3
        @Test
        void 저장값_있는_파일과_없는_파일이_섞이면_없는_파일만_재고_각자의_값으로_합산한다() {
            // given — file1 저장 1천(1크레딧), 미저장 파일은 2만 토큰(2크레딧)으로 측정된다
            when(tokenPolicy.measure(any())).thenReturn(20_000);

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), unmeasured.getId()))));

            // then
            verify(tokenPolicy).measure(withId("file-3"));
            verify(tokenPolicy, never()).measure(withId("file-1"));
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 3));
            QuizGenerationJob saved = jobRepository.findById(started.get(0).jobId()).orElseThrow();
            assertThat(saved.getFiles()).extracting(QuizGenerationJob.JobFile::getCredits).containsExactly(1, 2);
        }

        @Test
        void 저장값이_없어도_요청을_거부하지_않는다() {
            when(tokenPolicy.measure(any())).thenReturn(5_000);

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId()))));

            assertThat(started).hasSize(1);
            assertThat(jobRepository.count()).isEqualTo(1);
        }

        // 불변식 B-2
        @Test
        void 측정이_TokenCountException이면_차감도_잡도_없이_그대로_전파한다() {
            // given
            TokenCountException failure = new TokenCountException(
                    TokenCountException.FailureType.PROVIDER_FAILURE, "provider down");
            when(tokenPolicy.measure(any())).thenThrow(failure);

            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), unmeasured.getId())))))
                    .isSameAs(failure);
            verify(billingService, never()).charge(anyString(), anyList());
            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        // 불변식 B-2
        @Test
        void 측정이_SourceParseException이면_차감도_잡도_없이_그대로_전파한다() {
            // given
            SourceParseException failure = new SourceParseException("file-3", "옛 노트", new RuntimeException("broken"));
            when(tokenPolicy.measure(any())).thenThrow(failure);

            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId())))))
                    .isSameAs(failure);
            verify(billingService, never()).charge(anyString(), anyList());
            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        // 불변식 B-2 — 측정 실패는 요청 전체를 막는다. 앞 폴더만 차감되고 잡이 생기는 부분 성공이 없어야 한다.
        @Test
        void 여러_폴더_중_한_폴더의_측정이_실패하면_어느_폴더도_차감되거나_생성되지_않는다() {
            // given — 첫 폴더는 저장값 있는 파일만, 둘째 폴더의 미저장 파일 측정이 실패
            when(tokenPolicy.measure(any())).thenThrow(new TokenCountException(
                    TokenCountException.FailureType.PROVIDER_FAILURE, "provider down"));

            // when & then
            assertThatThrownBy(() -> reviewService.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file1.getId(), file2.getId())),
                    new FolderPlan(null, List.of(unmeasured.getId())))))
                    .isInstanceOf(TokenCountException.class);
            verify(billingService, never()).charge(anyString(), anyList());
            verify(billingService, never()).cancelCharge(anyString(), anyString(), anyInt());
            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        // 공정사용 거절은 측정(provider 호출) 전에 끝나야 한다 — 거절될 요청에 토큰 측정 비용을 쓰지 않는다.
        @Test
        void 공정사용_한도를_넘으면_측정하지_않고_거부한다() {
            ReviewService limited = serviceWith(1, fixedClock);
            when(tokenPolicy.measure(any())).thenReturn(1_000);

            assertThatThrownBy(() -> limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), unmeasured.getId())))))
                    .isInstanceOf(FairUseExceededException.class);
            verify(tokenPolicy, never()).measure(any());
        }
    }

    // 2026-10 개편 — 토큰 상한 철폐 후 유일한 생성량 가드.
    @Nested
    class 일일_공정사용 {

        @Test
        void 한도를_넘으면_측정_전에_과금도_잡도_없이_요청_전체를_거부한다() {
            // given — 한도 2인 정책에 3파일 요청
            ReviewService limited = serviceWith(2, fixedClock);
            Content file3 = contentRepository.save(
                    stored("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md", 1_000));

            // when & then
            assertThatThrownBy(() -> limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId(), file3.getId())))))
                    .isInstanceOfSatisfying(FairUseExceededException.class, e -> {
                        assertThat(e.limit()).isEqualTo(2);
                        assertThat(e.used()).isZero();
                        assertThat(e.requested()).isEqualTo(3);
                    });
            verify(billingService, never()).charge(anyString(), anyList());
            assertThat(jobRepository.count()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        @Test
        void 금일_사용분과_합쳐_한도를_넘으면_거부한다() {
            // given — 한도 3, 오늘 이미 2파일 잡을 시작했고 끝났다(진행 중이면 같은 요청은 중복으로 기존 잡을 받는다)
            ReviewService limited = serviceWith(3, fixedClock);
            List<StartedJob> first = limited.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));
            jobRepository.findById(first.get(0).jobId()).orElseThrow().succeed("folder-1");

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
            ReviewService limited = serviceWith(3, fixedClock);
            Content file3 = contentRepository.save(
                    stored("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md", 1_000));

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
        void 콘텐츠_없음이나_권한_거절은_생성_실패로_계측하지_않는다() {
            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of("ghost-file")))))
                    .isInstanceOf(ContentNotFoundException.class);

            assertThat(analytics.events).isEmpty();
        }

        // 요청 때 측정(토큰 미저장 파일)이 실패하면 잡이 없어 잡 실패 계측을 못 탄다 — 거절로 남긴다.
        // reason 은 API 응답 code 의 소문자(TOKEN_COUNT_FAILED / SOURCE_PARSE_FAILED).
        @Test
        void 요청_때_측정_실패는_응답_code_사유로_계측한다() {
            Content unmeasured = contentRepository.save(
                    Content.create("file-3", "member-1", "옛 노트", FileType.PDF, 30L, "https://s3/3.pdf"));
            when(tokenPolicy.measure(any())).thenThrow(new TokenCountException(
                    TokenCountException.FailureType.PROVIDER_FAILURE, "provider down"));

            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId())))))
                    .isInstanceOf(TokenCountException.class);

            assertRejectionRecorded("token_count_failed");
        }

        @Test
        void 요청_때_문서_해석_실패는_source_parse_failed_사유로_계측한다() {
            Content unmeasured = contentRepository.save(
                    Content.create("file-3", "member-1", "옛 노트", FileType.PDF, 30L, "https://s3/3.pdf"));
            when(tokenPolicy.measure(any())).thenThrow(
                    new SourceParseException(unmeasured.getId(), unmeasured.getName(), new RuntimeException("bad")));

            assertThatThrownBy(() -> reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId())))))
                    .isInstanceOf(SourceParseException.class);

            assertRejectionRecorded("source_parse_failed");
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

    // 2.0 호환 — 진행 중(PENDING·RUNNING)인 같은 요청(같은 회원·같은 파일 집합의 일반 생성 잡)이 다시 오면
    // 새 잡·차감 없이 기존 잡을 돌려준다. 판정은 폴더 단위, 파일 집합은 순서·중복 무관. 순차 요청만 다룬다(race 범위 밖).
    @Nested
    class 진행_중_동일_요청_중복_방지 {

        private QuizGenerationJob seedJob(String memberId, String folderName, QuizGenerationStatus status,
                                          String... fileIds) {
            List<QuizGenerationJob.JobFile> files = java.util.Arrays.stream(fileIds)
                    .map(id -> new QuizGenerationJob.JobFile(id, id, 1))
                    .toList();
            QuizGenerationJob job = QuizGenerationJob.start(memberId, folderName, files,
                    GenerationSource.FILE, FolderNameOrigin.USER);
            switch (status) {
                case PENDING -> { }
                case RUNNING -> job.run();
                case SUCCEEDED -> job.succeed("folder-done");
                case FAILED -> job.fail("실패");
                default -> throw new IllegalArgumentException(status.name());
            }
            return jobRepository.save(job);
        }

        // 불변식 C-1·C-2
        @Test
        void 진행_중인_같은_요청이면_기존_잡을_돌려주고_새_잡도_차감도_발사도_없다() {
            // given
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId(), file2.getId());

            // when — 요청 폴더명이 달라도 기존 잡의 이름·ID·상태를 돌려준다
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan("새 이름", List.of(file1.getId(), file2.getId()))));

            // then
            assertThat(started).containsExactly(
                    new StartedJob("기존 폴더", existing.getId(), QuizGenerationStatus.PENDING));
            assertThat(jobRepository.count()).isEqualTo(1);
            assertThat(totalChargedCredits()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        // 불변식 C-2 — RUNNING 도 진행 중이다
        @Test
        void 실행_중인_잡과_같은_요청이면_RUNNING_상태로_기존_잡을_돌려준다() {
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.RUNNING,
                    file1.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            assertThat(started).containsExactly(
                    new StartedJob("기존 폴더", existing.getId(), QuizGenerationStatus.RUNNING));
            assertThat(jobRepository.count()).isEqualTo(1);
            assertThat(totalChargedCredits()).isZero();
            assertThat(generationService.firedJobIds).isEmpty();
        }

        // 불변식 C-1 — 실제 흐름: 첫 요청이 만든 잡이 진행 중인 동안 같은 요청을 반복한다
        @Test
        void 같은_요청을_여러_번_보내도_차감은_첫_요청_한_번뿐이고_모두_같은_잡을_받는다() {
            // when
            List<StartedJob> first = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));
            List<StartedJob> second = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));
            List<StartedJob> third = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file2.getId(), file1.getId()))));

            // then
            String jobId = first.get(0).jobId();
            assertThat(second).extracting(StartedJob::jobId).containsExactly(jobId);
            assertThat(third).extracting(StartedJob::jobId).containsExactly(jobId);
            assertThat(allCharges()).containsExactly(new JobCharge(jobId, 2));
            assertThat(jobRepository.count()).isEqualTo(1);
            assertThat(generationService.firedJobIds).containsExactly(jobId);
        }

        // 불변식 C-2 — 집합 비교: 순서 무관
        @Test
        void 파일_순서가_달라도_같은_집합이면_중복이다() {
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId(), file2.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file2.getId(), file1.getId()))));

            assertThat(started).extracting(StartedJob::jobId).containsExactly(existing.getId());
            assertThat(jobRepository.count()).isEqualTo(1);
            assertThat(totalChargedCredits()).isZero();
        }

        // 불변식 C-2 — 집합 비교: 요청 안의 중복 ID 는 제거 후 비교
        @Test
        void 요청_파일_ID가_중복돼도_중복_제거한_집합이_같으면_중복이다() {
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId(), file2.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId(), file1.getId()))));

            assertThat(started).extracting(StartedJob::jobId).containsExactly(existing.getId());
            assertThat(jobRepository.count()).isEqualTo(1);
            assertThat(totalChargedCredits()).isZero();
        }

        // 불변식 C-3
        @Test
        void 기존_잡이_성공으로_끝났으면_같은_요청도_새로_생성하고_차감한다() {
            QuizGenerationJob done = seedJob("member-1", "기존 폴더", QuizGenerationStatus.SUCCEEDED,
                    file1.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            assertThat(started.get(0).jobId()).isNotEqualTo(done.getId());
            assertThat(started.get(0).status()).isEqualTo(QuizGenerationStatus.PENDING);
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
            assertThat(jobRepository.count()).isEqualTo(2);
            assertThat(generationService.firedJobIds).containsExactly(started.get(0).jobId());
        }

        // 불변식 C-3
        @Test
        void 기존_잡이_실패로_끝났으면_같은_요청도_새로_생성하고_차감한다() {
            QuizGenerationJob failed = seedJob("member-1", "기존 폴더", QuizGenerationStatus.FAILED,
                    file1.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            assertThat(started.get(0).jobId()).isNotEqualTo(failed.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
            assertThat(jobRepository.count()).isEqualTo(2);
            assertThat(generationService.firedJobIds).containsExactly(started.get(0).jobId());
        }

        // 불변식 C-3 — 실제 흐름: 첫 잡이 끝난 뒤 같은 요청은 다시 차감된다
        @Test
        void 첫_요청의_잡이_끝난_뒤_같은_요청은_다시_차감된다() {
            List<StartedJob> first = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));
            jobRepository.findById(first.get(0).jobId()).orElseThrow().succeed("folder-1");

            List<StartedJob> second = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            assertThat(second.get(0).jobId()).isNotEqualTo(first.get(0).jobId());
            assertThat(allCharges()).containsExactly(
                    new JobCharge(first.get(0).jobId(), 1),
                    new JobCharge(second.get(0).jobId(), 1));
        }

        // 불변식 C-4 — 부분집합
        @Test
        void 요청_파일이_진행_중_잡의_부분집합이면_별개_요청으로_새로_생성한다() {
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId(), file2.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            assertThat(started.get(0).jobId()).isNotEqualTo(existing.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
            assertThat(jobRepository.count()).isEqualTo(2);
        }

        // 불변식 C-4 — 상위집합
        @Test
        void 요청_파일이_진행_중_잡의_상위집합이면_별개_요청으로_새로_생성한다() {
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));

            assertThat(started.get(0).jobId()).isNotEqualTo(existing.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 2));
            assertThat(jobRepository.count()).isEqualTo(2);
        }

        // 불변식 C-4 — 크기는 같지만 원소가 다른 집합
        @Test
        void 파일_하나만_달라도_별개_요청으로_새로_생성한다() {
            Content file3 = contentRepository.save(
                    stored("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md", 1_000));
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId(), file2.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file3.getId()))));

            assertThat(started.get(0).jobId()).isNotEqualTo(existing.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 2));
        }

        // 불변식 C-5
        @Test
        void 다른_회원의_진행_중_잡과는_파일_집합이_같아도_묶이지_않는다() {
            // given — 파일 ID 가 같은 다른 회원의 진행 중 잡(ID 공간이 겹치는 최악의 경우)
            QuizGenerationJob others = seedJob("member-2", "남의 폴더", QuizGenerationStatus.PENDING,
                    file1.getId(), file2.getId());

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId(), file2.getId()))));

            // then
            assertThat(started.get(0).jobId()).isNotEqualTo(others.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 2));
            assertThat(jobRepository.findById(started.get(0).jobId()).orElseThrow().getMemberId())
                    .isEqualTo("member-1");
            assertThat(generationService.firedJobIds).containsExactly(started.get(0).jobId());
        }

        // 재생성 잡은 일반 생성 요청의 중복 판정 대상이 아니다 — 같은 파일을 가리켜도 무시한다
        @Test
        void 진행_중인_재생성_잡은_파일_집합이_같아도_중복으로_보지_않는다() {
            // given — 파일 목록을 가진 재생성 모드 잡(판정이 모드를 보는지 확인하려고 파일을 일부러 채운다)
            QuizGenerationJob regen = jobRepository.save(QuizGenerationJob.reconstitute(
                    "regen-1", "member-1", "재생성 폴더", QuizGenerationStatus.RUNNING, 0, null, null, null,
                    java.time.Instant.parse("2026-09-27T19:00:00Z"),
                    List.of(new QuizGenerationJob.JobFile(file1.getId(), "1주차", 1)),
                    GenerationSource.FILE, FolderNameOrigin.USER,
                    QuizGenerationMode.REGENERATE, "folder-9", "report-9"));

            // when
            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            // then
            assertThat(started.get(0).jobId()).isNotEqualTo(regen.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
            assertThat(jobRepository.count()).isEqualTo(2);
        }

        // 리그 문제집이 될 잡(리그 v3)은 일반 생성 요청의 중복 대상이 아니다 — 받아 가면 숨겨진 리그 문제집을 기다리게 된다
        @Test
        void 진행_중인_리그_문제집_잡은_파일_집합이_같아도_중복으로_보지_않는다() {
            // given
            QuizGenerationJob leagueJob = seedJob("member-1", "리그", QuizGenerationStatus.RUNNING, file1.getId());
            ReviewService service = serviceWith(50, fixedClock, List.of(leagueHookFor(java.util.Set.of(leagueJob.getId()))));

            // when
            List<StartedJob> started = service.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(file1.getId()))));

            // then
            assertThat(started.get(0).jobId()).isNotEqualTo(leagueJob.getId());
            assertThat(chargedJobs()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
            assertThat(jobRepository.count()).isEqualTo(2);
        }

        // 섞인 요청 — 새 폴더만 차감·발사, 반환은 요청 폴더 순서
        @Test
        void 중복_폴더와_새_폴더가_섞이면_새_폴더만_차감하고_요청_순서대로_돌려준다() {
            // given — file1 단독 폴더는 진행 중
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.RUNNING,
                    file1.getId());

            // when — [새 폴더(file2), 중복 폴더(file1)] 순서
            List<StartedJob> started = reviewService.startGeneration("member-1", List.of(
                    new FolderPlan("새 폴더", List.of(file2.getId())),
                    new FolderPlan("다른 이름", List.of(file1.getId()))));

            // then
            assertThat(started).hasSize(2);
            assertThat(started.get(0).folderName()).isEqualTo("새 폴더");
            assertThat(started.get(0).status()).isEqualTo(QuizGenerationStatus.PENDING);
            assertThat(started.get(0).jobId()).isNotEqualTo(existing.getId());
            assertThat(started.get(1)).isEqualTo(
                    new StartedJob("기존 폴더", existing.getId(), QuizGenerationStatus.RUNNING));
            assertThat(allCharges()).containsExactly(new JobCharge(started.get(0).jobId(), 1));
            assertThat(jobRepository.count()).isEqualTo(2);
            assertThat(generationService.firedJobIds).containsExactly(started.get(0).jobId());
        }

        // 섞인 요청 — 반대 순서에서도 순서를 지킨다
        @Test
        void 중복_폴더가_앞에_있어도_요청_순서대로_돌려준다() {
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    file1.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file1.getId())),
                    new FolderPlan("새 폴더", List.of(file2.getId()))));

            assertThat(started).extracting(StartedJob::folderName).containsExactly("기존 폴더", "새 폴더");
            assertThat(started.get(0).jobId()).isEqualTo(existing.getId());
            assertThat(allCharges()).containsExactly(new JobCharge(started.get(1).jobId(), 1));
        }

        // 모든 폴더가 중복 — 차감 합계 0, 새 잡 0
        @Test
        void 모든_폴더가_중복이면_차감도_새_잡도_없다() {
            QuizGenerationJob a = seedJob("member-1", "A", QuizGenerationStatus.PENDING, file1.getId());
            QuizGenerationJob b = seedJob("member-1", "B", QuizGenerationStatus.RUNNING, file2.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file2.getId())),
                    new FolderPlan(null, List.of(file1.getId()))));

            assertThat(started).containsExactly(
                    new StartedJob("B", b.getId(), QuizGenerationStatus.RUNNING),
                    new StartedJob("A", a.getId(), QuizGenerationStatus.PENDING));
            assertThat(allCharges()).isEmpty();
            assertThat(jobRepository.count()).isEqualTo(2);
            assertThat(generationService.firedJobIds).isEmpty();
        }

        // 중복 폴더는 공정사용 요청량에 세지 않는다 — 이미 시작된 잡의 파일이 사용량에 들어가 있으므로 이중 계산 금지
        @Test
        void 중복_폴더의_파일은_공정사용_요청량에_세지_않는다() {
            // given — 한도 3, 진행 중 잡(2파일)이 이미 사용량 2로 집계된다
            ReviewService limited = serviceWith(3, fixedClock);
            seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING, file1.getId(), file2.getId());
            Content file3 = contentRepository.save(
                    stored("file-3", "member-1", "3주차", FileType.MD, 30L, "https://s3/3.md", 1_000));

            // when — 중복 폴더(2파일)를 세면 2+2+1 > 3 으로 거절, 안 세면 2+1 = 3 으로 통과
            List<StartedJob> started = limited.startGeneration("member-1", List.of(
                    new FolderPlan(null, List.of(file1.getId(), file2.getId())),
                    new FolderPlan(null, List.of(file3.getId()))));

            // then
            assertThat(started).hasSize(2);
            assertThat(allCharges()).containsExactly(new JobCharge(started.get(1).jobId(), 1));
        }

        // 중복 폴더는 측정도 하지 않는다(B×C) — 토큰 미저장 파일이라도 provider 호출 없음
        @Test
        void 중복_폴더의_토큰_미저장_파일은_측정하지_않는다() {
            Content unmeasured = contentRepository.save(
                    Content.create("file-3", "member-1", "옛 노트", FileType.PDF, 30L, "https://s3/3.pdf"));
            QuizGenerationJob existing = seedJob("member-1", "기존 폴더", QuizGenerationStatus.PENDING,
                    unmeasured.getId());

            List<StartedJob> started = reviewService.startGeneration("member-1",
                    List.of(new FolderPlan(null, List.of(unmeasured.getId()))));

            assertThat(started).extracting(StartedJob::jobId).containsExactly(existing.getId());
            verify(tokenPolicy, never()).measure(any());
            assertThat(totalChargedCredits()).isZero();
        }
    }

    // 모든 charge 호출에 실린 잡별 청구 내역(호출 0회면 빈 목록) — 중복 요청이 차감을 만들지 않는지 볼 때 쓴다
    @SuppressWarnings("unchecked")
    private List<JobCharge> allCharges() {
        ArgumentCaptor<List<JobCharge>> captor = ArgumentCaptor.forClass(List.class);
        verify(billingService, atLeast(0)).charge(eq("member-1"), captor.capture());
        return captor.getAllValues().stream().flatMap(List::stream).toList();
    }

    private int totalChargedCredits() {
        return allCharges().stream().mapToInt(JobCharge::credits).sum();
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
                    new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null, null, null, null, null,
                    null, null, 0, List.of());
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
        public void deleteById(String jobId) {
            store.remove(jobId);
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

        // 진행 중 동일 요청 중복 방지용 — 그 회원의 PENDING·RUNNING 잡
        @Override
        public List<QuizGenerationJob> findAllUnfinishedByMemberId(String memberId) {
            return store.values().stream()
                    .filter(job -> job.getMemberId().equals(memberId))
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
