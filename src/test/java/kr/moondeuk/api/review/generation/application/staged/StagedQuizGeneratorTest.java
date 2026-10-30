package kr.moondeuk.api.review.generation.application.staged;

import static org.mockito.ArgumentMatchers.isNotNull;
import static org.mockito.ArgumentMatchers.isNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.task.SyncTaskExecutor;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunker;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking;
import kr.moondeuk.api.review.generation.application.sentence.SentenceChunking.SentenceChunk;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration;
import kr.moondeuk.api.review.generation.domain.staged.StagedTranscription;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.support.FakeS3ContentReader;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration.Topic;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.support.TrackPromptsSupport;
import kr.moondeuk.api.support.StagedPromptsSupport;

class StagedQuizGeneratorTest {

    private static final String TRANSCRIBE_MODEL = "openai:transcribe";
    private static final String GENERATION_MODEL = "openai:generate";
    private static final String MD_URL = "s3://member/m/note.md";
    private static final String TXT_URL = "s3://member/m/note.txt";
    private static final Content PDF = Content.create("pdf-1", "m", "강의.pdf", FileType.PDF, 10L, "s3://pdf");
    private static final Content DOCX = Content.create("docx-1", "m", "노트.docx", FileType.DOCX, 10L, "s3://docx");
    private static final Content MD = Content.create("md-1", "m", "노트.md", FileType.MD, 10L, MD_URL);
    private static final Content TXT = Content.create("txt-1", "m", "노트.txt", FileType.TXT, 10L, TXT_URL);

    private TranscribeStage transcribeStage;
    private SentenceChunker chunker;
    private StagedChunkRunner runner;
    private FakeS3ContentReader contentReader;

    @BeforeEach
    void setUp() {
        transcribeStage = mock(TranscribeStage.class);
        chunker = mock(SentenceChunker.class);
        runner = mock(StagedChunkRunner.class);
        contentReader = new FakeS3ContentReader();
    }

    private StagedQuizGenerator generator(SentenceChunker sentenceChunker) {
        return generator(sentenceChunker, false);
    }

    private StagedQuizGenerator generator(SentenceChunker sentenceChunker, boolean routerEnabled) {
        return new StagedQuizGenerator(new StagedSourceText(transcribeStage, contentReader), sentenceChunker, runner,
                StagedPromptsSupport.realDefaults(), TrackPromptsSupport.realDefaults(),
                new GenerationModels(GENERATION_MODEL, "openai:title"), TRANSCRIBE_MODEL, routerEnabled,
                new SyncTaskExecutor());
    }

    private StagedQuizGenerator generator() {
        return generator(chunker);
    }

    private static StagedTranscription transcription(String text) {
        return new StagedTranscription(List.of(), text, text.length(), 1L, List.of());
    }

    // 청크 n 개짜리 청킹 결과 — 청크마다 문장 1개
    private static SentenceChunking chunking(int chunks) {
        List<Fragment> sentences = new ArrayList<>();
        List<SentenceChunk> result = new ArrayList<>();
        for (int i = 0; i < chunks; i++) {
            sentences.add(new Fragment(i, 0, null, "문장 " + (i + 1)));
            result.add(new SentenceChunk(i + 1, i, i + 1, 4, List.of(0), "청크 " + (i + 1)));
        }
        return new SentenceChunking(sentences, new double[0], 0, null, result, StagedOptions.defaults().chunk());
    }

    private static GeneratedQuiz quiz(String question) {
        return quiz(question, true);
    }

    private static GeneratedQuiz quiz(String question, boolean evidenceMatched) {
        return new GeneratedQuiz(question, "가", List.of("가", "나", "다", "라"), 1, false, "근거", List.of(),
                evidenceMatched);
    }

    private static ChunkOutcome completed(int index, int quizzes) {
        List<GeneratedQuiz> generated = IntStream.rangeClosed(1, quizzes).mapToObj(q -> quiz(index + "-" + q))
                .toList();
        return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, "제목 " + index, "목표 " + index,
                List.of(new Concept(1, "개념", "정의")), generated, 0, List.of(), List.of(), 1L);
    }

    private static ChunkOutcome skipped(int index) {
        return new ChunkOutcome(index, ChunkStatus.SKIPPED, null, null, "", "목표", List.of(), List.of(), 0, List.of(),
                List.of(), 1L);
    }

    private static ChunkOutcome failed(int index) {
        return new ChunkOutcome(index, ChunkStatus.FAILED, "generate", "OpenAiApiException: 429", "제목", "목표",
                List.of(new Concept(1, "개념", "정의")), List.of(), 0, List.of(), List.of(), 1L);
    }

    private void runnerReturns(ChunkOutcome... outcomes) {
        for (ChunkOutcome outcome : outcomes) {
            when(runner.run(eq(outcome.index()), anyString(), anyList(), any(), any(), any(), anyInt(), any(),
                    any(), any()))
                    .thenReturn(outcome);
        }
    }

    @Test
    void pdf는_전사본을_문장_청킹해_청크별로_돌린다() {
        // given
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any()))
                .thenReturn(transcription("<<<PAGE 1>>>\n프로세스는 실행 중인 프로그램이다."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(completed(1, 1), completed(2, 1));

        // when
        StagedGeneration generation = generator().generate(PDF);

        // then
        ArgumentCaptor<List<Chunk>> chunks = ArgumentCaptor.captor();
        verify(chunker).chunk(chunks.capture(), eq(StagedOptions.defaults().chunk()));
        assertThat(chunks.getValue()).extracting(Chunk::getText)
                .containsExactly("<<<PAGE 1>>>\n프로세스는 실행 중인 프로그램이다.");
        ArgumentCaptor<StagedModels> models = ArgumentCaptor.captor();
        verify(runner, times(2)).run(anyInt(), anyString(), anyList(), any(), models.capture(), isNull(), eq(3),
                eq(1), isNull(), any());
        assertThat(models.getValue())
                .isEqualTo(new StagedModels(TRANSCRIBE_MODEL, GENERATION_MODEL, GENERATION_MODEL, GENERATION_MODEL,
                        GENERATION_MODEL));
        assertThat(generation.topics()).extracting(StagedGeneration.Topic::seq).containsExactly(1, 2);
        assertThat(generation.quizzes()).extracting(QuizCommand::question).containsExactly("1-1", "2-1");
    }

    @Test
    void 운영_경로는_개념_상한_없이_추출한다() {
        // given — 청크당 개념 수는 모델이 문서를 보고 정한다(상한 null)
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(completed(1, 1));

        // when
        generator().generate(PDF);

        // then
        verify(runner).run(eq(1), anyString(), anyList(), any(), any(), isNull(), anyInt(), any(), any(), any());
    }

    @Test
    void 완료_청크가_제목과_쪽_구분자를_되살린_원문을_가진_주제가_된다() {
        // given — 청크 1 은 3·4쪽에 걸친 문장 둘, 청크 2 는 4쪽 문장 하나
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        List<Fragment> sentences = List.of(new Fragment(0, 0, "p3", "A."), new Fragment(1, 0, "p4", "B."),
                new Fragment(2, 0, "p4", "C."));
        List<SentenceChunk> chunks = List.of(new SentenceChunk(1, 0, 2, 4, List.of(0), "A.\nB."),
                new SentenceChunk(2, 2, 3, 2, List.of(0), "C."));
        when(chunker.chunk(anyList(), any())).thenReturn(new SentenceChunking(sentences, new double[0], 0, null,
                chunks, StagedOptions.defaults().chunk()));
        runnerReturns(completed(1, 1), completed(2, 1));

        // when
        StagedGeneration generation = generator().generate(PDF);

        // then
        assertThat(generation.topics()).extracting(StagedGeneration.Topic::title).containsExactly("제목 1", "제목 2");
        assertThat(generation.topics()).extracting(StagedGeneration.Topic::sourceText)
                .containsExactly("<<<PAGE 3>>>\nA.\n<<<PAGE 4>>>\nB.", "<<<PAGE 4>>>\nC.");
        assertThat(generation.topics().get(0).concepts()).extracting(StagedGeneration.TopicConcept::name)
                .containsExactly("개념");
        assertThat(generation.quizzes()).extracting(QuizCommand::topicId)
                .containsExactly(generation.topics().get(0).id(), generation.topics().get(1).id());
    }

    @Test
    void docx도_전사_경로를_탄다() {
        // given
        when(transcribeStage.run(eq(DOCX), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(completed(1, 1));

        // when
        generator().generate(DOCX);

        // then
        verify(transcribeStage).run(eq(DOCX), any(), any(), eq(TRANSCRIBE_MODEL), any());
    }

    @Test
    void md는_전사없이_원문을_청킹한다() {
        // given
        contentReader.register(MD_URL, "# 제목\n\n스레드는 실행 흐름이다.".getBytes(StandardCharsets.UTF_8));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(completed(1, 2));

        // when
        StagedGeneration generation = generator().generate(MD);

        // then
        verifyNoInteractions(transcribeStage);
        ArgumentCaptor<List<Chunk>> chunks = ArgumentCaptor.captor();
        verify(chunker).chunk(chunks.capture(), any());
        assertThat(chunks.getValue()).extracting(Chunk::getText).containsExactly("# 제목\n\n스레드는 실행 흐름이다.");
        assertThat(generation.quizzes()).hasSize(2);
    }

    @Test
    void cp949_txt를_디코드한다() {
        // given
        contentReader.register(TXT_URL, "가나다 라마바.".getBytes(Charset.forName("MS949")));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(completed(1, 1));

        // when
        generator().generate(TXT);

        // then
        ArgumentCaptor<List<Chunk>> chunks = ArgumentCaptor.captor();
        verify(chunker).chunk(chunks.capture(), any());
        assertThat(chunks.getValue()).extracting(Chunk::getText).containsExactly("가나다 라마바.");
    }

    @Test
    void 공백뿐인_md는_EmptyQuizSourceException() {
        // given
        contentReader.register(MD_URL, " \n\t\n ".getBytes(StandardCharsets.UTF_8));

        // when & then
        assertThatThrownBy(() -> generator().generate(MD)).isInstanceOf(EmptyQuizSourceException.class);
        verifyNoInteractions(chunker, runner);
    }

    @Test
    void 한_문장_md도_청크_하나로_생성한다() {
        // given: 짧은 문서 폴백 없이 실제 문장 청킹이 청크 하나를 만든다
        EmbeddingClient embeddings = mock(EmbeddingClient.class);
        when(embeddings.embedAll(anyList())).thenAnswer(call -> ((List<?>) call.getArgument(0)).stream()
                .map(text -> new float[] {1f, 0f}).toList());
        contentReader.register(MD_URL, "캐시는 자주 쓰는 데이터를 가까이 둔다.".getBytes(StandardCharsets.UTF_8));
        runnerReturns(completed(1, 1));

        // when
        StagedGeneration generation = generator(new SentenceChunker(embeddings)).generate(MD);

        // then
        assertThat(generation.topics()).hasSize(1);
        assertThat(generation.quizzes()).hasSize(1);
    }

    @Test
    void 일부_청크_실패는_나머지_문항을_남긴다() {
        // given
        when(transcribeStage.run(any(), any(), any(), anyString(), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(3));
        runnerReturns(completed(1, 2), failed(2), completed(3, 1));

        // when
        StagedGeneration generation = generator().generate(PDF);

        // then
        assertThat(generation.topics()).extracting(StagedGeneration.Topic::seq).containsExactly(1, 3);
        assertThat(generation.quizzes()).extracting(QuizCommand::question).containsExactly("1-1", "1-2", "3-1");
    }

    @Test
    void 모든_청크가_개념_0이면_ConceptExtractionEmptyException() {
        // given
        when(transcribeStage.run(any(), any(), any(), anyString(), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(skipped(1), skipped(2));

        // when & then
        assertThatThrownBy(() -> generator().generate(PDF)).isInstanceOf(ConceptExtractionEmptyException.class);
    }

    @Test
    void 유지_문항_0이면_NoValidQuizException() {
        // given: 하나는 개념 없음, 하나는 생성 실패 — 남은 문항이 없다
        when(transcribeStage.run(any(), any(), any(), anyString(), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(skipped(1), failed(2));

        // when & then
        assertThatThrownBy(() -> generator().generate(PDF)).isInstanceOf(NoValidQuizException.class);
    }

    @Test
    void 근거_미매칭_판정_문항은_저장하지_않는다() {
        // given: 필터가 채택 전에 미매칭으로 뺀 문항(DEV-652)과 채택 문항이 섞인 청크
        when(transcribeStage.run(any(), any(), any(), anyString(), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(new ChunkOutcome(1, ChunkStatus.COMPLETED, null, null, "제목", "목표",
                List.of(new Concept(1, "개념", "정의")), List.of(quiz("1-1", false), quiz("1-2", true)), 0,
                List.of(new FilterVerdict(1, true, "ok", 95).asUnmatched(), new FilterVerdict(2, true, "ok", 80)),
                List.of(), 1L));

        // when
        StagedGeneration generation = generator().generate(PDF);

        // then
        assertThat(generation.quizzes()).extracting(QuizCommand::question).containsExactly("1-2");
    }

    @Test
    void 근거_미매칭_판정만_남으면_NoValidQuizException() {
        // given: 완료 청크지만 문항 전부 미매칭으로 제외 — 저장할 문항이 없다(DEV-628·652)
        when(transcribeStage.run(any(), any(), any(), anyString(), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(new ChunkOutcome(1, ChunkStatus.COMPLETED, null, null, "제목", "목표",
                List.of(new Concept(1, "개념", "정의")), List.of(quiz("1-1", false), quiz("1-2", false)), 0,
                List.of(new FilterVerdict(1, true, "ok", 95).asUnmatched(),
                        new FilterVerdict(2, true, "ok", 80).asUnmatched()),
                List.of(), 1L));

        // when & then
        assertThatThrownBy(() -> generator().generate(PDF)).isInstanceOf(NoValidQuizException.class);
    }

    @Test
    void 라우터가_꺼져_있으면_라우팅_없이_돌리고_FACT로_싣는다() {
        // given
        contentReader.register(MD_URL, "프로세스는 실행 중인 프로그램이다.".getBytes(StandardCharsets.UTF_8));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(completed(1, 1));

        // when
        StagedGeneration generation = generator().generate(MD);

        // then
        verify(runner).run(eq(1), anyString(), anyList(), any(), any(), any(), anyInt(), any(), isNull(), any());
        assertThat(generation.topics()).extracting(Topic::knowledgeType).containsExactly(KnowledgeType.FACT);
    }

    @Test
    void 라우터가_켜져_있으면_청크별_트랙을_싣는다() {
        // given — 청크 2개가 각각 FACT·RULE 로 분류됐다
        contentReader.register(MD_URL, "프로세스는 실행 중인 프로그램이다.".getBytes(StandardCharsets.UTF_8));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(withType(completed(1, 1), KnowledgeType.FACT), withType(completed(2, 1), KnowledgeType.RULE));

        // when
        StagedGeneration generation = generator(chunker, true).generate(MD);

        // then — 라우팅 설정을 넘기고, 주제는 청크 순서대로 그 트랙을 갖는다
        verify(runner, times(2)).run(anyInt(), anyString(), anyList(), any(), any(), any(), anyInt(), any(),
                isNotNull(), any());
        assertThat(generation.topics()).extracting(Topic::knowledgeType)
                .containsExactly(KnowledgeType.FACT, KnowledgeType.RULE);
    }

    private static ChunkOutcome withType(ChunkOutcome o, KnowledgeType type) {
        return new ChunkOutcome(o.index(), o.status(), o.stage(), o.error(), o.title(), o.learningGoal(), o.concepts(),
                o.generated(), o.dropped(), o.verdicts(), o.calls(), o.durationMs(), type, "사유");
    }

    @Test
    void 문항_수_상한이_없다() {
        // given
        when(transcribeStage.run(any(), any(), any(), anyString(), any())).thenReturn(transcription("본문."));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(4));
        runnerReturns(completed(1, 10), completed(2, 10), completed(3, 10), completed(4, 10));

        // when
        StagedGeneration generation = generator().generate(PDF);

        // then
        assertThat(generation.quizzes()).hasSize(40);
    }

    // 진행률 신호(DEV-655) — 원문은 준비·청킹을 직접 알리고, 전사·청크 스텝은 같은 진행률 객체를 넘겨 하위 단계가 알린다
    @Test
    void md는_다운로드_후_읽기_끝_45_청킹_후_50을_알린다() {
        // given
        contentReader.register(MD_URL, "스레드는 실행 흐름이다.".getBytes(StandardCharsets.UTF_8));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(completed(1, 1), completed(2, 1));
        List<Integer> reported = new ArrayList<>();

        // when
        generator().generate(MD, new StagedProgress(reported::add));

        // then — 러너는 목이라 스텝 신호가 없다. 원문도 전사 형식과 같은 구간(DEV-655)
        assertThat(reported).containsExactly(45, 50);
    }

    @Test
    void pdf는_전사_단계와_청크_러너에_같은_진행률_객체를_넘기고_청킹_후_50을_알린다() {
        // given — 전사 단계 목이 실제처럼 창 1개를 자르고 전사했다고 알린다
        List<Integer> reported = new ArrayList<>();
        StagedProgress progress = new StagedProgress(reported::add);
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), eq(progress))).thenAnswer(invocation -> {
            progress.windowsSliced(1);
            progress.windowTranscribed();
            return transcription("<<<PAGE 1>>>\n프로세스는 실행 중인 프로그램이다.");
        });
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(completed(1, 1), completed(2, 1));

        // when
        generator().generate(PDF, progress);

        // then
        verify(runner, times(2)).run(anyInt(), anyString(), anyList(), any(), any(), any(), anyInt(), any(),
                any(), eq(progress));
        assertThat(reported).containsExactly(5, 45, 50);
    }

    // 단어장(DEV-658) — 청크 러너는 VOCAB 청크에 단어 항목만 담고, 파일 단위로 100개를 골라 템플릿 문항을 만든다
    private static ChunkOutcome vocab(int index, int from, int count) {
        List<VocabEntry> entries = IntStream.range(from, from + count)
                .mapToObj(i -> new VocabEntry("word" + i, "뜻" + i, "| word" + i + " | 뜻" + i + " |", List.of(), true))
                .toList();
        return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, "단어장 " + index, "", List.of(), List.of(),
                0, List.of(), List.of(), 1L, KnowledgeType.VOCAB, "단어표", entries);
    }

    @Test
    void VOCAB_청크_문항은_파일_전체에서_100개로_제한된다() {
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(vocab(1, 0, 1500), vocab(2, 1500, 1500));

        StagedGeneration generation = generator().generate(PDF);

        assertThat(generation.quizzes()).hasSize(100);
        assertThat(generation.topics()).extracting(Topic::seq).containsExactly(1, 2);
        assertThat(generation.topics()).allSatisfy(topic -> assertThat(topic.quizzes()).hasSize(50));
    }

    @Test
    void VOCAB이_아닌_청크_문항은_상한_없이_그대로다() {
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(2));
        runnerReturns(vocab(1, 0, 300), completed(2, 150));

        StagedGeneration generation = generator().generate(PDF);

        assertThat(generation.quizzes()).hasSize(250);
    }

    @Test
    void VOCAB_주제는_knowledge_type_VOCAB으로_저장된다() {
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(vocab(1, 0, 10));

        StagedGeneration generation = generator().generate(PDF);

        assertThat(generation.topics()).singleElement().satisfies(topic -> {
            assertThat(topic.knowledgeType()).isEqualTo(KnowledgeType.VOCAB);
            assertThat(topic.concepts()).hasSize(10);
        });
    }

    @Test
    void 같은_파일이면_VOCAB_선택과_보기가_매번_같다() {
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(vocab(1, 0, 500));

        List<QuizCommand> first = generator().generate(PDF).quizzes();
        List<QuizCommand> second = generator().generate(PDF).quizzes();

        assertThat(second).extracting(QuizCommand::answer).containsExactlyElementsOf(
                first.stream().map(QuizCommand::answer).toList());
        assertThat(second).extracting(QuizCommand::choices).containsExactlyElementsOf(
                first.stream().map(QuizCommand::choices).toList());
    }

    @Test
    void VOCAB_항목이_보기를_못_만들_만큼_적으면_빈_퀴즈_예외다() {
        when(transcribeStage.run(eq(PDF), any(), any(), eq(TRANSCRIBE_MODEL), any())).thenReturn(transcription("전사본"));
        when(chunker.chunk(anyList(), any())).thenReturn(chunking(1));
        runnerReturns(vocab(1, 0, 1));

        assertThatThrownBy(() -> generator().generate(PDF)).isInstanceOf(NoValidQuizException.class);
    }
}

