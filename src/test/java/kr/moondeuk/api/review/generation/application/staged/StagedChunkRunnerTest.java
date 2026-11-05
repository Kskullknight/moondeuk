package kr.moondeuk.api.review.generation.application.staged;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.util.ArrayDeque;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.support.FakeLlmClient;
import kr.moondeuk.api.support.StagedPromptsSupport;
import kr.moondeuk.api.support.TrackPromptsSupport;

// 청크 러너의 트랙 라우팅(DEV-630) — 라우팅이 없으면 route 호출 없이 현행 프롬프트, 있으면 route → 트랙 묶음으로 개념·생성·필터.
// route 가 폴백해도 청크는 실패하지 않고 PROCESS(현행) 묶음으로 끝까지 간다.
class StagedChunkRunnerTest {

    private static final String TEXT = "TCP 는 연결형 프로토콜이다.";
    private static final List<Fragment> SENTENCES = List.of(new Fragment(0, 0, null, TEXT));
    private static final StagedModels MODELS = new StagedModels("m-t", "m-c", "m-g", "m-f", null);

    private FakeLlmClient llmClient;
    private StagedChunkRunner runner;
    private StagedPrompts prompts;
    private TrackPromptDefaults trackDefaults;

    @BeforeEach
    void setUp() {
        llmClient = new FakeLlmClient();
        LlmConcurrencyLimiter limiter = new LlmConcurrencyLimiter(8);
        runner = new StagedChunkRunner(new ConceptStage(llmClient, limiter), new GenerateStage(llmClient, limiter),
                new FilterStage(llmClient, limiter), new RouteStage(llmClient, limiter, new SimpleMeterRegistry()));
        prompts = StagedPromptsSupport.realDefaults().defaults();
        trackDefaults = TrackPromptsSupport.realDefaults();
        respond("concepts", """
                {"title":"T","learningGoal":"G","concepts":["TCP: 연결형"]}
                """);
        respond("quizzes_with_evidence", """
                {"quizzes":[{"conceptIndex":1,"question":"TCP 의 연결 방식은?","answer":"연결형",
                  "choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false,"evidence":"TCP 는 연결형 프로토콜이다."}]}
                """);
        respond("quiz_filter", """
                {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                """);
    }

    // 큐 경로(DEV-694) — ④ 생성 워커와 ⑤ 필터 워커가 묶음 하나씩 부른다. 청크 러너의 묶음 처리와 같은 규칙이다
    @Nested
    class 묶음_단위_호출 {

        private final List<Concept> local = List.of(new Concept(1, "TCP", "연결형"));

        @Test
        void 묶음_생성은_묶음_안_개념_번호로_문항을_만들고_근거_위치를_찾는다() {
            // when
            StagedChunkRunner.GeneratedBatch batch = runner.generateBatch(TEXT, SENTENCES, local, prompts, MODELS, 3, 1);

            // then
            assertThat(batch.quizzes()).singleElement().satisfies(quiz -> {
                assertThat(quiz.conceptIndex()).isEqualTo(1);
                assertThat(quiz.evidenceMatched()).isTrue();
            });
            assertThat(batch.dropped()).isZero();
        }

        @Test
        void 묶음_필터는_판정을_돌려주고_유지_문항은_판정과_개념당_상한으로_고른다() {
            // given
            List<GeneratedQuiz> generated = runner.generateBatch(TEXT, SENTENCES, local, prompts, MODELS, 3, 1).quizzes();

            // when
            StagedChunkRunner.FilteredBatch filtered = runner.filterBatch(TEXT, SENTENCES, local, generated, prompts,
                    MODELS, 3, 1, java.util.Set.of(), java.util.Map.of(), 1);

            // then
            assertThat(filtered.verdicts()).extracting(FilterVerdict::keep).containsExactly(true);
            assertThat(StagedChunkRunner.keptQuizzes(filtered.quizzes(), filtered.verdicts(), 1))
                    .containsExactlyElementsOf(filtered.quizzes());
        }

        @Test
        void 유지_문항은_판정이_없는_문항을_남기고_개념당_상한을_넘는_유지_판정은_점수_순으로_뺀다() {
            // given — 같은 개념: 1·2 유지(점수 90·80), 3 판정 없음 → 상한 1 이면 점수 높은 1 과 판정 없는 3
            GeneratedQuiz q1 = quiz("Q1", 1);
            GeneratedQuiz q2 = quiz("Q2", 1);
            GeneratedQuiz q3 = quiz("Q3", 1);
            List<FilterVerdict> verdicts = List.of(new FilterVerdict(1, true, "ok", 90, false, false),
                    new FilterVerdict(2, true, "ok", 80, false, false));

            // when
            List<GeneratedQuiz> uncapped = StagedChunkRunner.keptQuizzes(List.of(q1, q2, q3), verdicts, null);
            List<GeneratedQuiz> capped = StagedChunkRunner.keptQuizzes(List.of(q1, q2, q3), verdicts, 1);

            // then
            assertThat(uncapped).extracting(GeneratedQuiz::question).containsExactly("Q1", "Q2", "Q3");
            assertThat(capped).extracting(GeneratedQuiz::question).containsExactly("Q1", "Q3");
        }

        @Test
        void 단어장_청크는_개념_생성_필터_없이_단어_항목만_담는다() {
            // given
            String vocab = "apple - 사과\nbanana - 바나나\ncherry - 체리\ngrape - 포도\nlemon - 레몬";
            List<Fragment> lines = List.of(new Fragment(0, 0, "p3", vocab));

            // when
            ChunkOutcome outcome = runner.vocab(2, vocab, lines, prompts, MODELS, "단어 목록");

            // then
            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(outcome.knowledgeType()).isEqualTo(KnowledgeType.VOCAB);
            assertThat(outcome.vocab()).extracting(VocabEntry::term)
                    .containsExactly("apple", "banana", "cherry", "grape", "lemon");
            assertThat(outcome.title()).isEqualTo("apple ~ lemon");
            assertThat(llmClient.structuredPrompts).isEmpty();
        }

        private GeneratedQuiz quiz(String question, int concept) {
            return new GeneratedQuiz(question, "a", List.of("a", "b"), concept, false, TEXT, List.of(), true);
        }
    }

    @Nested
    class 라우팅_없음 {

        @Test
        void 라우팅이_없으면_route를_부르지_않고_현행_프롬프트를_쓴다() {
            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, 3, 3, 1, null);

            assertThat(llmClient.structuredPrompts).noneMatch(p -> p.startsWith(RouteStage.SCHEMA_NAME + "\n"));
            assertThat(llmClient.structuredSystemPrompts.get(0)).isEqualTo(prompts.conceptSystem());
            assertThat(promptOf("quiz_filter")).contains("\nQ1. ").contains("\nQ4. ");
            assertThat(outcome.knowledgeType()).isNull();
            assertThat(outcome.routeReason()).isNull();
        }
    }

    @Nested
    class 라우팅_있음 {

        @Test
        void 라우팅이_있으면_트랙_프롬프트로_개념_생성_필터를_돈다() {
            respond(RouteStage.SCHEMA_NAME, """
                    {"knowledgeType":"QUANTITATIVE","reason":"계산 위주"}
                    """);

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, 3, 3, 1,
                    TrackRouting.from(trackDefaults));

            KnowledgeTrackPrompts quant = trackDefaults.of(KnowledgeType.QUANTITATIVE);
            assertThat(llmClient.structuredSystemPrompts.get(1)).isEqualTo(quant.conceptSystem());
            assertThat(promptOf("quizzes_with_evidence")).contains("이 지시가 우선");
            assertThat(promptOf("quiz_filter")).doesNotContain("\nQ1. ").contains(quant.filterRuleOverrides().get("Q4"));
            assertThat(outcome.knowledgeType()).isEqualTo(KnowledgeType.QUANTITATIVE);
            assertThat(outcome.routeReason()).isEqualTo("계산 위주");
        }

        @Test
        void route_폴백이어도_청크는_완료되고_PROCESS_묶음을_쓴다() {
            llmClient.structuredErrors.put(RouteStage.SCHEMA_NAME,
                    new ArrayDeque<>(List.of(new IllegalStateException("400"))));

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, 3, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(outcome.knowledgeType()).isEqualTo(KnowledgeType.PROCESS);
            assertThat(llmClient.structuredSystemPrompts.get(1)).isEqualTo(prompts.conceptSystem());
        }

        @Test
        void route_호출_기록이_청크_호출_기록에_들어간다() {
            respond(RouteStage.SCHEMA_NAME, """
                    {"knowledgeType":"FACT","reason":"R"}
                    """);

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, 3, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.calls().get(0).kind()).isEqualTo("route");
        }

        @Test
        void route_모델_슬롯을_쓴다() {
            respond(RouteStage.SCHEMA_NAME, """
                    {"knowledgeType":"FACT","reason":"R"}
                    """);
            StagedModels models = new StagedModels("m-t", "m-c", "m-g", "m-f", "m-route");

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, models, 3, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.calls().get(0).modelId()).isEqualTo("m-route");
        }
    }

    // 개념 상한이 없어지자 한 번에 84문항(개념 28 × 3)을 요청한 생성 호출이 빈 배열로 끝났다(2026-10-21 실측, 42문항까지는 정상).
    // 개념을 GENERATE_BATCH_CONCEPTS 개씩 나눠 생성·필터를 돌리고, 묶음 안 번호를 청크 전체 번호로 되돌린다
    @Nested
    class 개념_묶음 {

        @Test
        void 개념이_묶음_크기_이하면_생성_필터를_한_번씩_부른다() {
            respond("concepts", conceptsJson(StagedChunkRunner.GENERATE_BATCH_CONCEPTS));

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(promptsOf("quizzes_with_evidence")).hasSize(1);
            assertThat(promptsOf("quiz_filter")).hasSize(1);
        }

        @Test
        void 개념이_묶음_크기를_넘으면_10개씩_나눠_생성한다() {
            respond("concepts", conceptsJson(23));

            runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            List<String> generates = promptsOf("quizzes_with_evidence");
            assertThat(generates).hasSize(3);
            assertThat(generates.get(0)).contains("[1] C1:").contains("[10] C10:").doesNotContain("C11:");
            assertThat(generates.get(1)).contains("[1] C11:").contains("[10] C20:").doesNotContain("C21:");
            assertThat(generates.get(2)).contains("[1] C21:").contains("[3] C23:").doesNotContain("[4] ");
        }

        @Test
        void 묶음별_개념_번호를_청크_전체_번호로_되돌린다() {
            respond("concepts", conceptsJson(12));
            respond("quizzes_with_evidence", quizzesJson(1), quizzesJson(2));

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            // 묶음 1 의 개념 1 → 1, 묶음 2 의 개념 2 → 12
            assertThat(outcome.generated()).extracting(ChunkOutcome.GeneratedQuiz::conceptIndex).containsExactly(1, 12);
            assertThat(outcome.concepts()).extracting(ChunkOutcome.Concept::index).startsWith(1, 2).endsWith(12);
        }

        @Test
        void 묶음별_필터_결과를_합쳐_개념마다_유지_문항을_고른다() {
            respond("concepts", conceptsJson(12));
            respond("quizzes_with_evidence", quizzesJson(1, 1), quizzesJson(2));
            respond("quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":60},{"quiz":2,"keep":true,"reason":"ok","score":90}]}
                    """, """
                    {"verdicts":[{"quiz":1,"keep":false,"reason":"A5","score":10}]}
                    """);

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            // 판정 번호는 청크 전체 문항 순서(1·2 = 묶음 1, 3 = 묶음 2). 묶음 1 은 개념 1 에 두 문항 → 점수 높은 2 만 유지.
            // 묶음 2 의 문항 3 은 규칙 탈락이지만 개념 12 에 통과 문항이 없어 보충으로 유지된다(점수 상위 채움)
            assertThat(outcome.verdicts()).extracting(ChunkOutcome.FilterVerdict::quiz).containsExactly(1, 2, 3);
            assertThat(outcome.verdicts()).extracting(ChunkOutcome.FilterVerdict::keep).containsExactly(false, true, true);
            assertThat(outcome.verdicts().get(0).overflow()).isTrue();
            assertThat(outcome.calls()).extracting(c -> c.kind())
                    .containsExactly("concept", "generate", "filter", "generate", "filter");
        }

        @Test
        void 묶음_번호를_되돌려도_근거_미매칭_판정은_그대로_남는다() {
            // given — 묶음 2 의 문항은 근거가 청크 원문에 없다(DEV-652: 채택 전에 unmatched 로 뺀다)
            respond("concepts", conceptsJson(12));
            respond("quizzes_with_evidence", quizzesJson(1), quizzesJson(2).replace("TCP 는 연결형 프로토콜이다.", "자료에 없는 문장"));
            respond("quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """);

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            assertThat(outcome.verdicts()).extracting(ChunkOutcome.FilterVerdict::quiz).containsExactly(1, 2);
            assertThat(outcome.verdicts()).extracting(ChunkOutcome.FilterVerdict::unmatched).containsExactly(false, true);
        }

        @Test
        void 개념_번호가_없는_문항의_유지_상한은_청크_단위로_적용한다() {
            // given — 두 묶음 모두 범위 밖 개념 번호(→ null) 문항 하나씩, 개념당 유지 1
            respond("concepts", conceptsJson(12));
            respond("quizzes_with_evidence", quizzesJson(99), quizzesJson(99));
            respond("quiz_filter", """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":90}]}
                    """, """
                    {"verdicts":[{"quiz":1,"keep":true,"reason":"ok","score":80}]}
                    """);

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            // 묶음마다 따로 세면 둘 다 남는다 — 청크 전체에서 null 묶음은 하나로 본다
            assertThat(outcome.generated()).extracting(ChunkOutcome.GeneratedQuiz::conceptIndex).containsOnlyNulls();
            assertThat(outcome.verdicts()).extracting(ChunkOutcome.FilterVerdict::keep).containsExactly(true, false);
            assertThat(outcome.verdicts().get(1).overflow()).isTrue();
        }

        @Test
        void 한_묶음의_생성이_실패하면_청크_실패로_처리한다() {
            respond("concepts", conceptsJson(12));
            llmClient.structuredErrors.put("quizzes_with_evidence",
                    new ArrayDeque<>(List.of(new IllegalStateException("boom"))));

            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            assertThat(outcome.status()).isEqualTo(ChunkStatus.FAILED);
            assertThat(outcome.stage()).isEqualTo("generate");
            assertThat(outcome.error()).contains("boom");
            assertThat(outcome.concepts()).hasSize(12);
        }

        @Test
        void 묶음_호출은_리미터_퍼밋을_호출마다_잡는다() {
            // 퍼밋 1개 — 묶음이 퍼밋을 쥔 채 다음 호출을 기다리면 멈춘다(회귀 방지: 러너는 퍼밋을 잡지 않는다)
            LlmConcurrencyLimiter single = new LlmConcurrencyLimiter(1);
            StagedChunkRunner narrow = new StagedChunkRunner(new ConceptStage(llmClient, single),
                    new GenerateStage(llmClient, single), new FilterStage(llmClient, single),
                    new RouteStage(llmClient, single, new SimpleMeterRegistry()),
                    java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
            respond("concepts", conceptsJson(25));

            ChunkOutcome outcome = assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
                    () -> narrow.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null));

            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(promptsOf("quizzes_with_evidence")).hasSize(3);
        }
    }

    @Nested
    class 빈_개념_다시_채우기 {

        private StagedChunkRunner refilling() {
            LlmConcurrencyLimiter limiter = new LlmConcurrencyLimiter(8);
            return new StagedChunkRunner(new ConceptStage(llmClient, limiter), new GenerateStage(llmClient, limiter),
                    new FilterStage(llmClient, limiter), new RouteStage(llmClient, limiter, new SimpleMeterRegistry()),
                    Runnable::run, true);
        }

        @Test
        void 필터_뒤_문항이_없는_개념만_한_번_더_생성해_채운다() {
            respond("concepts", conceptsJson(3));
            // 1차: 개념 1만 문항이 남는다 → 2차는 개념 2·3 만(묶음 안 번호 1·2 로 다시 매김) 요청하고, 돌아온 1·2 는 2·3 으로 되돌린다
            respond("quizzes_with_evidence", quizzesJson(1), quizzesJson(1, 2));

            ChunkOutcome outcome = refilling().run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            List<String> generates = promptsOf("quizzes_with_evidence");
            assertThat(generates).hasSize(2);
            assertThat(generates.get(1)).contains("[1] C2:").contains("[2] C3:").doesNotContain("C1:");
            assertThat(outcome.kept()).extracting(ChunkOutcome.GeneratedQuiz::conceptIndex).containsExactly(1, 2, 3);
            assertThat(promptsOf("quiz_filter")).hasSize(2);
        }

        @Test
        void 다시_채워도_비는_개념은_그대로_두고_세_번째_호출은_없다() {
            respond("concepts", conceptsJson(3));
            respond("quizzes_with_evidence", quizzesJson(1), quizzesJson(1));

            ChunkOutcome outcome = refilling().run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            assertThat(promptsOf("quizzes_with_evidence")).hasSize(2);
            assertThat(outcome.kept()).extracting(ChunkOutcome.GeneratedQuiz::conceptIndex).containsExactly(1, 2);
            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
        }

        @Test
        void 모든_개념에_문항이_있으면_다시_생성하지_않는다() {
            respond("concepts", conceptsJson(2));
            respond("quizzes_with_evidence", quizzesJson(1, 2));

            refilling().run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            assertThat(promptsOf("quizzes_with_evidence")).hasSize(1);
        }

        @Test
        void 기본_생성자는_다시_채우지_않는다() {
            respond("concepts", conceptsJson(3));
            respond("quizzes_with_evidence", quizzesJson(1));

            runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null);

            assertThat(promptsOf("quizzes_with_evidence")).hasSize(1);
        }
    }

    @Nested
    class 모델_슬롯 {

        @Test
        void route_모델이_비면_개념_모델로_정한다() {
            StagedModels resolved = new StagedModels(null, "m-c", null, null, " ").resolve("d-t", "d-g");

            assertThat(resolved.route()).isEqualTo("m-c");
            assertThat(new StagedModels(null, null, null, null, null).resolve("d-t", "d-g").route()).isEqualTo("d-g");
        }
    }

    // 진행률 신호(DEV-655) — 청크 1개 = 3스텝(개념·생성·필터), SKIPPED·FAILED 는 남은 스텝을 한꺼번에 알린다
    @Nested
    class 진행률 {

        private final java.util.List<Integer> reported = new java.util.ArrayList<>();

        private StagedProgress chunkProgress() {
            // 청크 1개 = 3스텝 → 50 + 50×k/3
            StagedProgress progress = new StagedProgress(reported::add);
            progress.prepared();
            progress.chunked(1);
            reported.clear();
            return progress;
        }

        @Test
        void 개념_생성_필터가_끝날_때마다_한_스텝씩_알린다() {
            // given
            StagedProgress progress = chunkProgress();

            // when
            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, 3, 3, 1, null, progress);

            // then
            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(reported).containsExactly(66, 83, 100);
        }

        @Test
        void 개념_묶음이_여럿이면_묶음마다_생성과_필터를_묶음_수로_나눈_스텝씩_알린다() {
            // given — 개념 15개 = 묶음 2개(10·5), 테스트 러너는 묶음을 차례로 돈다
            respond("concepts", conceptsJson(15));
            respond("quizzes_with_evidence", quizzesJson(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), quizzesJson(1, 2, 3, 4, 5));
            StagedProgress progress = chunkProgress();

            // when
            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, null, 3, 1, null, progress);

            // then — 스텝 1 → 1.5 → 2 → 2.5 → 3
            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(reported).containsExactly(66, 75, 83, 91, 100);
        }

        @Test
        void 개념이_없어_SKIPPED면_세_스텝을_한꺼번에_알린다() {
            // given
            respond("concepts", """
                    {"title":"T","learningGoal":"G","concepts":[]}
                    """);
            StagedProgress progress = chunkProgress();

            // when
            ChunkOutcome outcome = runner.run(1, TEXT, SENTENCES, prompts, MODELS, 3, 3, 1, null, progress);

            // then
            assertThat(outcome.status()).isEqualTo(ChunkStatus.SKIPPED);
            assertThat(reported).containsExactly(100);
        }
    }

    // 단어장 청크(DEV-658) — route 가 VOCAB 이면 개념·생성·필터 LLM 을 돌리지 않고 단어·뜻을 코드로 파싱해 결과에 담는다.
    // 문항은 파일 단위로 VocabQuizAssembler 가 만든다(여기서는 항목만). 파싱 항목이 VOCAB_MIN_PARSED 개 미만이면 개념 단계(LLM)로 쌍을 뽑는다
    @Nested
    class VOCAB_트랙 {

        private static final String TABLE = """
                | 번호 | 단어 | 뜻 |
                |---:|---|---|
                | 1 | a | 하나의 |
                | 2 | abandon | 버리다 |
                | 3 | able | 할 수 있는 |
                | 4 | aboard | 배로 |
                | 5 | abort | 유산하다 |
                | 6 | about | -에 대하여 |
                """;
        private static final List<Fragment> TABLE_SENTENCES = TABLE.lines()
                .map(line -> new Fragment(0, 0, "p3", line))
                .toList();
        private static final String LOOSE = """
                abandon
                  [동] 버리다, 포기하다
                  He abandoned the car.
                absent
                  [형] 부재의
                """;
        private static final List<Fragment> LOOSE_SENTENCES = LOOSE.lines()
                .map(line -> new Fragment(0, 0, "p7", line))
                .toList();

        @BeforeEach
        void routeVocab() {
            respond(RouteStage.SCHEMA_NAME, """
                    {"knowledgeType":"VOCAB","reason":"단어와 뜻 대응표"}
                    """);
        }

        @Test
        void VOCAB_청크는_개념_생성_필터_LLM을_부르지_않는다() {
            runner.run(1, TABLE, TABLE_SENTENCES, prompts, MODELS, null, 3, 1, TrackRouting.from(trackDefaults));

            assertThat(promptsOf("concepts")).isEmpty();
            assertThat(promptsOf("quizzes_with_evidence")).isEmpty();
            assertThat(promptsOf("quiz_filter")).isEmpty();
        }

        @Test
        void VOCAB_청크는_파싱한_항목을_결과에_담는다() {
            ChunkOutcome outcome = runner.run(1, TABLE, TABLE_SENTENCES, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(outcome.vocab()).extracting(VocabEntry::term)
                    .containsExactly("a", "abandon", "able", "aboard", "abort", "about");
            assertThat(outcome.vocab().get(1).meaning()).isEqualTo("버리다");
            assertThat(outcome.vocab().get(1).evidence()).isEqualTo("| 2 | abandon | 버리다 |");
            assertThat(outcome.vocab().get(1).pages()).containsExactly(3);
            // 문항은 파일 단위 선택이 만든다 — 청크 러너 단계에서는 비어 있다
            assertThat(outcome.generated()).isEmpty();
        }

        @Test
        void VOCAB_청크도_끝나면_청크_몫_3스텝을_알린다() {
            // 진행률(DEV-655) — 개념·생성·필터를 돌지 않아도 청크 1개 몫(50→100)을 채운다
            List<Integer> reported = new java.util.ArrayList<>();
            StagedProgress progress = new StagedProgress(reported::add);
            progress.prepared();
            progress.chunked(1);
            reported.clear();

            runner.run(1, TABLE, TABLE_SENTENCES, prompts, MODELS, null, 3, 1, TrackRouting.from(trackDefaults),
                    progress);

            assertThat(reported).containsExactly(100);
        }

        @Test
        void VOCAB_청크_결과에_지식_유형과_분류_사유가_남는다() {
            ChunkOutcome outcome = runner.run(1, TABLE, TABLE_SENTENCES, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.knowledgeType()).isEqualTo(KnowledgeType.VOCAB);
            assertThat(outcome.routeReason()).isEqualTo("단어와 뜻 대응표");
            assertThat(outcome.calls()).extracting(call -> call.kind()).containsExactly("route");
        }

        @Test
        void VOCAB_청크_파싱_항목이_5개_미만이면_LLM으로_쌍을_뽑는다() {
            respond("concepts", """
                    {"title":"단어","learningGoal":"G","concepts":["abandon: 버리다, 포기하다","absent: 부재의"]}
                    """);

            ChunkOutcome outcome = runner.run(1, LOOSE, LOOSE_SENTENCES, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(StagedChunkRunner.VOCAB_MIN_PARSED).isEqualTo(5);
            assertThat(llmClient.structuredSystemPrompts.get(1))
                    .isEqualTo(trackDefaults.of(KnowledgeType.VOCAB).conceptSystem());
            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(outcome.vocab()).extracting(VocabEntry::term).containsExactly("abandon", "absent");
            assertThat(outcome.vocab()).extracting(VocabEntry::meaning).containsExactly("버리다, 포기하다", "부재의");
            assertThat(outcome.vocab().get(0).pages()).containsExactly(7);
            assertThat(promptsOf("quizzes_with_evidence")).isEmpty();
            assertThat(promptsOf("quiz_filter")).isEmpty();
        }

        @Test
        void LLM_폴백_단어가_원문에_없으면_버린다() {
            respond("concepts", """
                    {"title":"단어","learningGoal":"G","concepts":["abandon: 버리다","zebra: 얼룩말"]}
                    """);

            ChunkOutcome outcome = runner.run(1, LOOSE, LOOSE_SENTENCES, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.vocab()).extracting(VocabEntry::term).containsExactly("abandon");
        }

        @Test
        void LLM_폴백이_비면_파싱한_항목을_그대로_쓴다() {
            respond("concepts", """
                    {"title":"단어","learningGoal":"G","concepts":[]}
                    """);
            String text = "abandon — 버리다\nabsent — 부재의";
            List<Fragment> sentences = text.lines().map(line -> new Fragment(0, 0, "p2", line)).toList();

            ChunkOutcome outcome = runner.run(1, text, sentences, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(promptsOf("concepts")).hasSize(1);
            assertThat(outcome.status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(outcome.vocab()).extracting(VocabEntry::term).containsExactly("abandon", "absent");
        }

        @Test
        void LLM_폴백도_0개면_청크를_SKIPPED로_둔다() {
            respond("concepts", """
                    {"title":"단어","learningGoal":"G","concepts":[]}
                    """);

            ChunkOutcome outcome = runner.run(1, LOOSE, LOOSE_SENTENCES, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.status()).isEqualTo(ChunkStatus.SKIPPED);
            assertThat(outcome.knowledgeType()).isEqualTo(KnowledgeType.VOCAB);
        }

        @Test
        void LLM_폴백_호출이_실패하면_청크를_FAILED로_둔다() {
            llmClient.structuredErrors.put("concepts", new ArrayDeque<>(List.of(new IllegalStateException("boom"))));

            ChunkOutcome outcome = runner.run(1, LOOSE, LOOSE_SENTENCES, prompts, MODELS, null, 3, 1,
                    TrackRouting.from(trackDefaults));

            assertThat(outcome.status()).isEqualTo(ChunkStatus.FAILED);
            assertThat(outcome.stage()).isEqualTo("concept");
        }
    }

    // 여러 개면 호출 순서대로 하나씩, 마지막 응답은 이후 호출에도 그대로
    private void respond(String schema, String... jsons) {
        llmClient.structuredResponses.put(schema, new ArrayDeque<>(List.of(jsons)));
    }

    private List<String> promptsOf(String schema) {
        return llmClient.structuredPrompts.stream().filter(p -> p.startsWith(schema + "\n")).toList();
    }

    private static String conceptsJson(int count) {
        StringBuilder concepts = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            concepts.append(i == 1 ? "" : ",").append("\"C").append(i).append(": d").append(i).append('"');
        }
        return "{\"title\":\"T\",\"learningGoal\":\"G\",\"concepts\":[" + concepts + "]}";
    }

    // 묶음 안 개념 번호마다 유효한 문항 하나
    private static String quizzesJson(int... conceptIndexes) {
        StringBuilder quizzes = new StringBuilder();
        for (int i = 0; i < conceptIndexes.length; i++) {
            quizzes.append(i == 0 ? "" : ",").append("""
                    {"conceptIndex":%d,"question":"질문 %d-%d?","answer":"연결형",
                     "choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false,"evidence":"TCP 는 연결형 프로토콜이다."}"""
                    .formatted(conceptIndexes[i], conceptIndexes[i], i));
        }
        return "{\"quizzes\":[" + quizzes + "]}";
    }

    private String promptOf(String schema) {
        return llmClient.structuredPrompts.stream().filter(p -> p.startsWith(schema + "\n")).findFirst().orElseThrow();
    }
}
