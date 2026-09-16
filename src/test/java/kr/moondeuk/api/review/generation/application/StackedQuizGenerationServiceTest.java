package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import kr.moondeuk.api.review.generation.application.dto.SegmentImportance;
import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult;
import kr.moondeuk.api.review.generation.application.dto.StackedOverrides;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.support.StackedSummaryPrompts;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;

class StackedQuizGenerationServiceTest {

    private static final String MEMBER = "member-1";
    private static final String FILE = "file-1";
    private static final String MODEL = "test.summary-model";

    private SplitPreviewService splitPreviewService;
    private LlmClient llmClient;
    private EmbeddingClient embeddingClient;
    private StackedQuizGenerationService service;

    @BeforeEach
    void setUp() {
        splitPreviewService = mock(SplitPreviewService.class);
        llmClient = mock(LlmClient.class);
        embeddingClient = mock(EmbeddingClient.class);
        // 기본: 모든 텍스트가 같은 방향 벡터 → 유사도 1 → 경계 없음 (단일 세그먼트)
        when(embeddingClient.embed(anyString())).thenReturn(new float[]{1f, 0f});
        // 기본 중요도: 모든 세그먼트 5 → 코드가 예산을 균등 배분
        when(llmClient.rateSegments(isNull(), anyString(), anyString(), anyInt())).thenAnswer(inv -> {
            int count = inv.getArgument(3);
            return java.util.stream.IntStream.range(0, count)
                    .mapToObj(k -> new SegmentImportance(k + 1, 5, "근거" + (k + 1)))
                    .toList();
        });
        service = newService(100_000);
    }

    private StackedQuizGenerationService newService(int maxInputTokens) {
        return newService(maxInputTokens, 30);
    }

    private StackedQuizGenerationService newService(int maxInputTokens, int totalQuizBudget) {
        return new StackedQuizGenerationService(splitPreviewService, llmClient, embeddingClient,
                StackedSummaryPrompts.realProvider(),
                new SegmentQuizGenerator(llmClient, StackedSummaryPrompts.realProvider()),
                maxInputTokens, 0.75, 2, totalQuizBudget, 0.4);
    }

    private void givenChunks(String... texts) {
        List<Chunk> chunks = Arrays.stream(texts).map(Chunk::of).toList();
        when(splitPreviewService.preview(MEMBER, FILE, null, null, null)).thenReturn(chunks);
    }

    @Test
    void 병합_크기_오버라이드는_스플리터로_전달된다() {
        // 청크 크기 실험용 — split-preview와 동일하게 요청 단위 오버라이드 허용 (null이면 기본값)
        when(splitPreviewService.preview(MEMBER, FILE, 1000, 6000, 100))
                .thenReturn(List.of(Chunk.of("전체 내용")));
        when(llmClient.generateQuizCommandsFromMarkdown("전체 내용")).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL, 1000, 6000, 100);

        assertThat(result.quizzes()).hasSize(1);
    }

    private static QuizCommand quiz() {
        return new QuizCommand("질문?", "정답", List.of("정답", "오답1", "오답2", "오답3"));
    }

    @Test
    void 청크가_하나면_요약_없이_바로_생성한다() {
        givenChunks("전체 내용");
        when(llmClient.generateQuizCommandsFromMarkdown("전체 내용")).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.chunkCount()).isEqualTo(1);
        assertThat(result.segmentCount()).isEqualTo(1);
        assertThat(result.steps()).isEmpty();
        assertThat(result.quizzes()).hasSize(1);
        verify(llmClient, never()).summarize(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void 경계가_없으면_끝에서_세그먼트_원문_전체로_한_번만_생성한다() {
        givenChunks("청크1", "청크2", "청크3");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("요약1", "요약12", "요약123");
        // 요약은 경계 신호용 손실 압축 — 생성은 세그먼트 원본 청크를 이어붙여 수행한다
        when(llmClient.generateQuizCommandsFromMarkdown(eq("청크1\n\n청크2\n\n청크3"), anyString()))
                .thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.chunkCount()).isEqualTo(3);
        assertThat(result.segmentCount()).isEqualTo(1);
        assertThat(result.steps()).hasSize(3);
        assertThat(result.steps().get(2).summary()).isEqualTo("요약123");
        assertThat(result.quizzes()).hasSize(1);
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString());
        // 청크2의 유사도(세그먼트 첫 측정)가 기준선을 만들어 청크3부터 판정된다
        assertThat(result.boundaries()).hasSize(2);
        assertThat(result.boundaries().get(0).baselineMean()).isNull();
        assertThat(result.boundaries().get(0).boundary()).isFalse();
        assertThat(result.boundaries().get(1).baselineMean()).isCloseTo(1.0, within(1e-9));
        assertThat(result.boundaries().get(1).boundary()).isFalse();
    }

    @Test
    void 유사도가_기준선_대비_급락하면_세그먼트를_끊고_각각_생성한다() {
        // 주제A 청크 3개 + 주제B 청크 1개. 요약/청크 텍스트에 담긴 주제로 임베딩 방향을 흉내낸다.
        givenChunks("주제A-1", "주제A-2", "주제A-3", "주제B-1");
        when(embeddingClient.embed(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f};
        });
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("주제A 요약(1-2)", "주제A 요약(1-3)");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        // 첫 쌍(A1·A2): sim=1 기준선 편입. 청크3(주제A): sim=1 유지. 청크4(주제B): sim=0 < 0.75×1 → 경계
        assertThat(result.segmentCount()).isEqualTo(2);
        assertThat(result.boundaries()).hasSize(3);
        assertThat(result.boundaries().get(2).boundary()).isTrue();
        assertThat(result.boundaries().get(2).similarity()).isCloseTo(0.0, within(1e-6));
        // 세그먼트1: 원본 청크 1~3을 이어붙여 생성 / 세그먼트2: 홀로 남은 마지막 청크는 원문으로 생성
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제A-1\n\n주제A-2\n\n주제A-3"), anyString());
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제B-1"), anyString());
        assertThat(result.quizzes()).hasSize(2);
    }

    @Test
    void 경계_청크_뒤에_청크가_남아있으면_새_세그먼트로_롤링을_재개한다() {
        givenChunks("주제A-1", "주제A-2", "주제A-3", "주제B-1", "주제B-2");
        when(embeddingClient.embed(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f};
        });
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("주제A 요약(1)", "주제A 요약(1-2)", "주제A 요약(1-3)",
                        "주제B 요약(1)", "주제B 요약(1-2)");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.segmentCount()).isEqualTo(2);
        // 세그먼트2는 경계 청크(B1) 단독 요약으로 새로 시작한다
        assertThat(result.steps()).hasSize(5);
        assertThat(result.steps().get(3).segment()).isEqualTo(2);
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제A-1\n\n주제A-2\n\n주제A-3"), anyString());
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제B-1\n\n주제B-2"), anyString());
        assertThat(result.quizzes()).hasSize(2);
        // 재시작 세그먼트도 첫 쌍(B1·B2) 유사도를 측정해 기준선에 편입한다
        assertThat(result.boundaries()).hasSize(4);
        assertThat(result.boundaries().get(3).baselineMean()).isNull();
        assertThat(result.boundaries().get(3).boundary()).isFalse();
    }

    @Test
    void 배분_입력은_세그먼트_요약이고_한_청크_세그먼트는_단독_요약이다() {
        givenChunks("주제A-1", "주제A-2", "주제A-3", "주제B-1");
        when(embeddingClient.embed(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f};
        });
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("주제A 요약(1)", "주제A 요약(1-2)", "주제A 요약(1-3)", "주제B 요약(1)");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        service.generate(MEMBER, FILE, MODEL);

        ArgumentCaptor<String> allocatePrompt = ArgumentCaptor.forClass(String.class);
        verify(llmClient).rateSegments(isNull(), anyString(), allocatePrompt.capture(), eq(2));
        assertThat(allocatePrompt.getValue()).contains("주제A 요약(1-3)").contains("주제B 요약(1)");
    }

    @Test
    void 가중치_0_세그먼트는_생성을_건너뛰고_배분_수가_지시문에_담긴다() {
        service = newService(100_000, 2);
        givenChunks("주제A-1", "주제A-2", "주제A-3", "주제B-1");
        when(embeddingClient.embed(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f};
        });
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("주제A 요약(1)", "주제A 요약(1-2)", "주제A 요약(1-3)", "주제B 요약(1)");
        // 세그먼트1만 중요(5), 세그먼트2는 출제 가치 없음(0) → 예산 2가 전부 세그먼트1로
        when(llmClient.rateSegments(isNull(), anyString(), anyString(), anyInt()))
                .thenReturn(List.of(new SegmentImportance(1, 5, "핵심"), new SegmentImportance(2, 0, "목차")));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(1)).generateQuizCommandsFromMarkdown(
                eq("주제A-1\n\n주제A-2\n\n주제A-3"), instruction.capture());
        // 중요도 근거는 생성에 넘기지 않는다 — 출제 대상 선택은 모델의 몫
        assertThat(instruction.getValue()).contains("2문제");
        assertThat(instruction.getValue()).doesNotContain("핵심").doesNotContain("목차");
        // 전역 맥락 복원 — 생성 지시문에 문서 전체 개요(다른 세그먼트 요약 포함)가 담긴다
        assertThat(instruction.getValue()).contains("주제A 요약(1-3)").contains("주제B 요약(1)");
        // 세그먼트별 배분 결과가 응답 메타에 담긴다
        assertThat(result.segments()).hasSize(2);
        assertThat(result.segments().get(0).allocated()).isEqualTo(2);
        assertThat(result.segments().get(0).weight()).isEqualTo(5);
        assertThat(result.segments().get(1).allocated()).isZero();
    }

    @Test
    void 첫_쌍_유사도가_기준선이_되어_청크3부터_경계를_감지한다() {
        givenChunks("주제A-1", "주제A-2", "주제B-1");
        when(embeddingClient.embed(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f};
        });
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("주제A 요약(1-2)");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        // 첫 쌍 sim=1이 기준선 → 청크3(주제B) sim=0 < 0.75×1 → 세 번째 청크에서 바로 경계
        assertThat(result.segmentCount()).isEqualTo(2);
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제A-1\n\n주제A-2"), anyString());
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제B-1"), anyString());
    }

    @Test
    void 첫_청크는_단독으로_요약된_뒤_두번째부터_롤링된다() {
        // 첫 두 청크를 붙여서 요약하지 않는다 — 청크1 단독 요약 후 청크2부터 일반 롤링 (모든 청크가 같은 루프)
        givenChunks("첫번째 청크 본문", "두번째 청크 본문");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("요약1", "요약12");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        service.generate(MEMBER, FILE, MODEL);

        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2)).summarize(eq(MODEL), anyString(), prompts.capture(), anyInt());
        assertThat(prompts.getAllValues().get(0))
                .contains("첫번째 청크 본문").doesNotContain("두번째 청크 본문");
        assertThat(prompts.getAllValues().get(1)).contains("요약1").contains("두번째 청크 본문");
    }

    @Test
    void 예산은_가중치_비율로_나뉘고_동률은_앞_세그먼트가_받는다() {
        // 예산 3, 가중치 5/5 → 1.5/1.5 → 바닥 1+1, 남은 1개는 동률이라 앞 세그먼트 → 2+1
        service = newService(100_000, 3);
        givenChunks("주제A-1", "주제A-2", "주제A-3", "주제B-1");
        when(embeddingClient.embed(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f};
        });
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("주제A 요약(1-2)", "주제A 요약(1-3)");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.segments().get(0).allocated()).isEqualTo(2);
        assertThat(result.segments().get(1).allocated()).isEqualTo(1);
        // 배분 수(1개)가 문항 수 지시로 반영된다
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제B-1"), instruction.capture());
        assertThat(instruction.getValue()).contains("1문제");
    }

    @Test
    void 생성이_배분_수보다_많은_문항을_내면_잘라낸다() {
        service = newService(100_000, 1);
        givenChunks("청크1", "청크2");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("요약12");
        // 배분 1개인데 3문제를 반환 — 배분 수 계약을 코드가 강제한다
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString()))
                .thenReturn(List.of(quiz(), quiz(), quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.quizzes()).hasSize(1);
    }

    @Test
    void 요약_목표_길이는_청크_평균에_목표_배율을_곱해_정한다() {
        // 배율 0.4 — 단독: 10×0.4=4자. 롤링1: 평균15×0.4=6자. 롤링2: 평균14×0.4=5자.
        // 모델이 목표를 어겨 긴 요약(100자)을 내놔도 다음 목표가 따라 커지지 않는다(되먹임 차단)
        givenChunks("가".repeat(10), "나".repeat(20), "다".repeat(12));
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("요".repeat(100), "요".repeat(100), "요".repeat(100));
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        service.generate(MEMBER, FILE, MODEL);

        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(3)).summarize(eq(MODEL), anyString(), prompts.capture(), anyInt());
        assertThat(prompts.getAllValues().get(0)).contains("4자");
        assertThat(prompts.getAllValues().get(1)).contains("6자");
        assertThat(prompts.getAllValues().get(2)).contains("5자");
    }

    @Test
    void 요약_출력_상한은_목표의_1_5배_토큰이고_하한은_512다() {
        // 작은 목표(4·6자)는 하한 512토큰 — 어떤 토크나이저 기준으로도 목표 길이 요약은 잘리지 않는다
        givenChunks("가".repeat(10), "나".repeat(20));
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("요약12");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        service.generate(MEMBER, FILE, MODEL);

        verify(llmClient, times(2)).summarize(eq(MODEL), anyString(), anyString(), eq(512));
    }

    @Test
    void 요약_출력_상한은_큰_목표에서는_목표_문자의_1_5배다() {
        // 목표 3000×0.4=1200자 → 상한 1800토큰 (한국어 최악 토크나이저 1자≈1.5토큰에서도 목표만큼 쓸 수 있음)
        givenChunks("가".repeat(3000), "나".repeat(3000));
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("요약12");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        service.generate(MEMBER, FILE, MODEL);

        verify(llmClient, times(2)).summarize(eq(MODEL), anyString(), anyString(), eq(1800));
    }

    @Test
    void 단계별_메타데이터에_세그먼트와_모델이_기록된다() {
        givenChunks("청크1", "청크2");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("요약12");
        when(llmClient.generateQuizCommandsFromMarkdown(any())).thenReturn(List.of(quiz()));

        StackedGenerationResult result = service.generate(MEMBER, FILE, MODEL);

        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps().get(0).step()).isEqualTo(1);
        assertThat(result.steps().get(0).segment()).isEqualTo(1);
        assertThat(result.steps().get(0).modelId()).isEqualTo(MODEL);
        assertThat(result.steps().get(0).inputTokens()).isPositive();
        assertThat(result.steps().get(0).outputTokens()).isPositive();
    }

    @Test
    void 토큰_마진_초과_시_재압축을_한_번_시도하고_그래도_초과면_중단한다() {
        // 마진을 아주 작게 잡아 초과를 강제한다 — 재압축 결과도 마진(10토큰)을 넘는 길이로 응답
        service = newService(10);
        givenChunks("청크1", "청크2", "청크3");
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt()))
                .thenReturn("아주 긴 요약이 나왔다고 가정하는 응답",
                        "재압축을 했는데도 여전히 마진을 크게 넘는 매우 긴 압축 결과가 반환되었다고 가정하는 응답 문자열");

        assertThatThrownBy(() -> service.generate(MEMBER, FILE, MODEL))
                .isInstanceOf(IllegalStateException.class);
        // 첫 요약 + 재압축 — 최소 2회 호출됐어야 한다
        verify(llmClient, atLeast(2)).summarize(eq(MODEL), anyString(), anyString(), anyInt());
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString());
    }

    @Test
    void 단독_요약할_청크가_마진을_넘으면_요약_호출_없이_중단한다() {
        // 세그먼트 시작 청크는 단독 요약이라 재압축 구제가 불가능하다 — 호출 전 검증만으로 중단해야 한다
        service = newService(10);
        givenChunks("가".repeat(30), "나".repeat(30));
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("요약1");
        when(llmClient.generateQuizCommandsFromMarkdown(any())).thenReturn(List.of(quiz()));

        assertThatThrownBy(() -> service.generate(MEMBER, FILE, MODEL))
                .isInstanceOf(IllegalStateException.class);
        verify(llmClient, never()).summarize(anyString(), anyString(), anyString(), anyInt());
        verify(llmClient, never()).generateQuizCommandsFromMarkdown(anyString());
    }

    @Test
    void 코사인_유사도는_직교_벡터에서_0_동일_벡터에서_1이다() {
        assertThat(StackedQuizGenerationService.cosine(new float[]{1, 0}, new float[]{0, 1}))
                .isCloseTo(0.0, within(1e-9));
        assertThat(StackedQuizGenerationService.cosine(new float[]{1, 2}, new float[]{1, 2}))
                .isCloseTo(1.0, within(1e-9));
    }

    @Test
    void 휴리스틱_토큰_추정은_한글을_2자당_1토큰으로_센다() {
        // "가나다라" 4자 → 2토큰, "abcd" 4자 → 1토큰
        assertThat(StackedQuizGenerationService.estimateTokens("가나다라")).isEqualTo(2);
        assertThat(StackedQuizGenerationService.estimateTokens("abcd")).isEqualTo(1);
    }

    @Test
    void 오버라이드는_예산과_경계_임계를_프로퍼티_대신_쓴다() {
        // given — 프로퍼티 예산 30·α 0.75. 오버라이드 예산 2·α 0.0(경계 절대 없음)
        List<Chunk> chunks = List.of(Chunk.of("주제A-1"), Chunk.of("주제A-2"), Chunk.of("주제B-1"));
        when(embeddingClient.embed(anyString())).thenAnswer(inv ->
                ((String) inv.getArgument(0)).contains("주제B") ? new float[]{0f, 1f} : new float[]{1f, 0f});
        when(llmClient.summarize(eq(MODEL), anyString(), anyString(), anyInt())).thenReturn("요약");
        when(llmClient.generateQuizCommandsFromMarkdown(anyString(), anyString())).thenReturn(List.of(quiz()));

        // when
        StackedGenerationResult result = service.generateFromChunks(chunks, MODEL, null,
                new StackedOverrides(2, 0.0, null));

        // then — α 0이면 sim < 0이 불가능해 세그먼트 1개, 예산 2가 그 세그먼트에 배분
        assertThat(result.segmentCount()).isEqualTo(1);
        assertThat(result.segments().get(0).allocated()).isEqualTo(2);
        ArgumentCaptor<String> instruction = ArgumentCaptor.forClass(String.class);
        verify(llmClient).generateQuizCommandsFromMarkdown(eq("주제A-1\n\n주제A-2\n\n주제B-1"), instruction.capture());
        assertThat(instruction.getValue()).contains("2문제");
    }
}
