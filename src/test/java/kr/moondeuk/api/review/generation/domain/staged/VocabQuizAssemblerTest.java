package kr.moondeuk.api.review.generation.domain.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// VOCAB 파일 단위 선택·템플릿 문항(DEV-658) — 청크별로 파싱해 둔 단어 항목을 파일 전체에서 모아 LIMIT(100)개를 균등 간격으로 고르고,
// "뜻 → 단어" 객관식 문항을 만든다. 오답은 같은 파일의 다른 단어. 고른 단어만 개념이 되고 원래 청크의 주제에 붙는다.
class VocabQuizAssemblerTest {

    private static final long SEED = 42L;

    private static VocabEntry entry(String term, String meaning) {
        return new VocabEntry(term, meaning, "| " + term + " | " + meaning + " |", List.of(3), true);
    }

    // w0001..wNNNN — 뜻도 단어마다 다르게
    private static List<VocabEntry> entries(int from, int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> entry(String.format("w%04d", i), "뜻" + i))
                .toList();
    }

    // 숫자 없는 영문 단어 — "영어로 하면?" 문구는 영문 단어(알파벳·공백·하이픈)에만 쓰인다
    private static String alpha(int i) {
        return "w" + (char) ('a' + i / 676 % 26) + (char) ('a' + i / 26 % 26) + (char) ('a' + i % 26);
    }

    private static ChunkOutcome vocabChunk(int index, List<VocabEntry> vocab) {
        return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, "단어장 " + index, "", List.of(), List.of(),
                0, List.of(), List.of(), 1L, KnowledgeType.VOCAB, "단어표", vocab);
    }

    private static ChunkOutcome factChunk(int index, int quizzes) {
        List<GeneratedQuiz> generated = IntStream.rangeClosed(1, quizzes)
                .mapToObj(q -> new GeneratedQuiz("Q" + q, "가", List.of("가", "나"), 1, false))
                .toList();
        return new ChunkOutcome(index, ChunkStatus.COMPLETED, null, null, "사실 " + index, "",
                List.of(new Concept(1, "개념", "정의")), generated, 0, List.of(), List.of(), 1L, KnowledgeType.FACT,
                "사실");
    }

    private static List<GeneratedQuiz> quizzesOf(List<ChunkOutcome> outcomes) {
        return outcomes.stream().flatMap(outcome -> outcome.kept().stream()).toList();
    }

    @Nested
    class 선택 {

        @Test
        void 항목이_100개_이하면_전부_문항이_된다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 37))), Set.of(), SEED);

            assertThat(quizzesOf(result)).hasSize(37);
        }

        @Test
        void 항목이_100개를_넘으면_100개만_고른다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 3000))), Set.of(),
                    SEED);

            assertThat(quizzesOf(result)).hasSize(VocabQuizAssembler.LIMIT).hasSize(100);
        }

        @Test
        void 선택은_문서_전체에_균등_간격이다() {
            List<VocabEntry> selected = VocabQuizAssembler.select(entries(0, 3000), Set.of(), 100);

            // 3000 / 100 = 30 간격 — 앞쪽 알파벳에 쏠리지 않고 끝까지 고르게 퍼진다
            assertThat(selected).hasSize(100);
            assertThat(selected).extracting(VocabEntry::term)
                    .contains("w0000", "w0030", "w1500", "w2970")
                    .doesNotContain("w0001", "w0002");
        }

        @Test
        void 청크를_가로질러_고른다() {
            // 청크마다 1000개 — 청크별 상한이 아니라 파일 전체 100개, 청크마다 약 1/3 씩
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 1000)),
                    vocabChunk(2, entries(1000, 1000)), vocabChunk(3, entries(2000, 1000))), Set.of(), SEED);

            assertThat(quizzesOf(result)).hasSize(100);
            assertThat(result).allSatisfy(outcome -> assertThat(outcome.kept()).hasSizeBetween(33, 34));
        }

        @Test
        void 같은_단어는_한_번만_센다() {
            List<VocabEntry> vocab = List.of(entry("Apple", "사과"), entry("apple", "사과나무"), entry("bear", "곰"),
                    entry("cat", "고양이"), entry("dog", "개"));

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            assertThat(result.get(0).concepts()).extracting(Concept::name)
                    .containsExactly("Apple", "bear", "cat", "dog");
        }

        @Test
        void 제외할_단어를_빼고_100개를_고른다() {
            Set<String> excluded = Set.of("w0000", "W0030");

            List<VocabEntry> selected = VocabQuizAssembler.select(entries(0, 3000), excluded, 100);

            assertThat(selected).hasSize(100);
            assertThat(selected).extracting(VocabEntry::term).doesNotContain("w0000", "w0030");
        }

        @Test
        void 파일_단위_적용도_제외할_단어를_문항에서_뺀다() {
            List<VocabEntry> all = entries(0, 120);
            Set<String> excluded = new java.util.HashSet<>();
            all.subList(0, 50).forEach(e -> excluded.add(e.term().toUpperCase()));

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, all)), excluded, SEED);

            assertThat(quizzesOf(result)).hasSize(70);
            assertThat(result.get(0).concepts()).extracting(Concept::name)
                    .noneMatch(term -> excluded.contains(term.toUpperCase()));
        }

        @Test
        void 제외_후_남은_단어가_100개_미만이면_남은_만큼만_고른다() {
            List<VocabEntry> all = entries(0, 120);
            Set<String> excluded = new java.util.HashSet<>();
            all.subList(0, 50).forEach(e -> excluded.add(e.term()));

            List<VocabEntry> selected = VocabQuizAssembler.select(all, excluded, 100);

            assertThat(selected).hasSize(70);
            assertThat(selected).extracting(VocabEntry::term).doesNotContainAnyElementsOf(excluded);
        }
    }

    @Nested
    class 문항 {

        @Test
        void 선택_순번대로_뜻_단어와_단어_뜻을_번갈아_낸다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(
                    List.of(vocabChunk(1, List.of(entry("abandon", "버리다"), entry("bear", "곰"),
                            entry("cat", "고양이"), entry("dog", "개")))), Set.of(), SEED);

            List<GeneratedQuiz> quizzes = quizzesOf(result);
            // 짝수 번째(0-base) — 뜻을 주고 단어를 묻는다
            assertThat(quizzes.get(0).question()).contains("버리다").doesNotContain("abandon");
            assertThat(quizzes.get(0).answer()).isEqualTo("abandon");
            assertThat(quizzes.get(2).answer()).isEqualTo("cat");
            // 홀수 번째 — 단어를 주고 뜻을 묻는다
            assertThat(quizzes.get(1).question()).contains("bear").doesNotContain("곰");
            assertThat(quizzes.get(1).answer()).isEqualTo("곰");
            assertThat(quizzes.get(3).answer()).isEqualTo("개");
        }

        @Test
        void 단어_뜻_문항은_정답이_뜻이고_보기가_다른_단어의_뜻이다() {
            List<VocabEntry> vocab = entries(0, 300);
            List<String> meanings = vocab.stream().map(VocabEntry::meaning).toList();

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            List<GeneratedQuiz> wordToMeaning = quizzesOf(result).stream()
                    .filter(quiz -> meanings.contains(quiz.answer())).toList();
            assertThat(wordToMeaning).hasSize(50)
                    .allSatisfy(quiz -> assertThat(meanings).containsAll(quiz.choices()));
        }

        @Test
        void 단어_뜻_문항_보기에_같은_뜻이_겹치지_않는다() {
            // dog(두 번째 → 단어→뜻): egg 는 정답과 같은 뜻, fox·vixen 은 서로 같은 뜻 — 보기는 개·고양이·여우·닭
            List<VocabEntry> vocab = List.of(entry("cat", "고양이"), entry("dog", "개"), entry("egg", "개"),
                    entry("fox", "여우"), entry("vixen", "여우"), entry("hen", "닭"));

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            GeneratedQuiz dog = quizzesOf(result).get(1);
            assertThat(dog.question()).contains("dog");
            assertThat(dog.choices()).containsExactlyInAnyOrder("개", "고양이", "여우", "닭");
        }

        @Test
        void 단어_뜻_문항은_품사가_같은_뜻을_오답으로_우선한다() {
            List<VocabEntry> vocab = new ArrayList<>(List.of(entry("noun", "명사"), entry("run", "달리다"),
                    entry("eat", "먹다"), entry("sing", "노래하다"), entry("walk", "걷다")));
            for (int i = 0; i < 20; i++) {
                vocab.add(entry("noun" + i, "명사" + i));
                vocab.add(entry("adj" + i, "아름다운" + i + "의"));
            }

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            GeneratedQuiz run = quizzesOf(result).get(1);
            assertThat(run.answer()).isEqualTo("달리다");
            assertThat(run.choices()).containsExactlyInAnyOrder("달리다", "먹다", "노래하다", "걷다");
        }

        @Test
        void 영어로_하면_문구는_단어가_영문일_때만_쓴다() {
            List<VocabEntry> han = IntStream.range(0, 300)
                    .mapToObj(i -> entry(String.valueOf((char) ('一' + i)), "뜻" + i)).toList();

            List<ChunkOutcome> hanResult = VocabQuizAssembler.apply(List.of(vocabChunk(1, han)), Set.of(), SEED);
            List<VocabEntry> eng = IntStream.range(0, 300).mapToObj(i -> entry(alpha(i), "뜻" + i)).toList();
            List<ChunkOutcome> engResult = VocabQuizAssembler.apply(List.of(vocabChunk(1, eng)), Set.of(), SEED);

            assertThat(quizzesOf(hanResult)).hasSize(100).noneMatch(quiz -> quiz.question().contains("영어로"));
            assertThat(quizzesOf(engResult)).anyMatch(quiz -> quiz.question().contains("영어로"));
        }

        @Test
        void 영어로_하면_문구는_받침에_따라_을_를을_고른다() {
            List<String> noBatchim = List.of("사과", "나무", "바다", "모자", "의자", "우유", "기차", "포도", "치마", "소주");
            List<String> batchim = List.of("책상", "가방", "연필", "사람", "얼굴", "수박", "우산", "지갑", "창문", "신발");
            List<VocabEntry> vocab = new ArrayList<>();
            for (int i = 0; i < 300; i++) {
                List<String> words = i % 2 == 0 ? noBatchim : batchim;
                vocab.add(entry(alpha(i), words.get((i / 2) % 10)));
            }

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            List<String> english = quizzesOf(result).stream().map(GeneratedQuiz::question)
                    .filter(question -> question.contains("영어로")).toList();
            assertThat(english).isNotEmpty().allSatisfy(question -> {
                String meaning = question.substring(1, question.indexOf('\'', 1));
                String particle = batchim.contains(meaning) ? "을" : "를";
                assertThat(question).isEqualTo("'" + meaning + "'" + particle + " 영어로 하면?");
            });
        }

        @Test
        void 방향마다_문구가_두_가지_이상_섞여_나온다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 300))), Set.of(),
                    SEED);

            List<String> questions = quizzesOf(result).stream().map(GeneratedQuiz::question).toList();
            long meaningToWordForms = java.util.stream.Stream.of("인 단어는?", "에 해당하는 단어는?", " 영어로 하면?")
                    .filter(form -> questions.stream().anyMatch(q -> q.endsWith(form))).count();
            long wordToMeaningForms = java.util.stream.Stream.of("의 뜻은?", ", 무슨 뜻일까?")
                    .filter(form -> questions.stream().anyMatch(q -> q.endsWith(form))).count();
            assertThat(meaningToWordForms).isGreaterThanOrEqualTo(2);
            assertThat(wordToMeaningForms).isEqualTo(2);
        }

        @Test
        void 정답은_보기에_정확히_한_번_있다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 300))), Set.of(),
                    SEED);

            assertThat(quizzesOf(result)).hasSize(100).allSatisfy(quiz -> {
                assertThat(quiz.choices()).hasSize(4).doesNotHaveDuplicates();
                assertThat(quiz.choices()).filteredOn(quiz.answer()::equals).hasSize(1);
                assertThat(new QuizCommand(quiz.question(), quiz.answer(), quiz.choices()).hasValidChoices()).isTrue();
            });
        }

        @Test
        void 오답은_같은_파일_다른_단어에서_고른다() {
            List<VocabEntry> vocab = entries(0, 300);
            List<String> terms = vocab.stream().map(VocabEntry::term).toList();

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            List<GeneratedQuiz> meaningToWord = quizzesOf(result).stream()
                    .filter(quiz -> terms.contains(quiz.answer())).toList();
            assertThat(meaningToWord).hasSize(50)
                    .allSatisfy(quiz -> assertThat(terms).containsAll(quiz.choices()));
        }

        @Test
        void 오답은_제외_단어와_선택되지_않은_단어도_쓸_수_있다() {
            // 오답 풀은 파일 전체 — 이번에 문항으로 고르지 않은 단어도 오답이 될 수 있다
            List<VocabEntry> vocab = entries(0, 300);

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            List<String> answers = quizzesOf(result).stream().map(GeneratedQuiz::answer).toList();
            assertThat(quizzesOf(result).stream().flatMap(q -> q.choices().stream()))
                    .anyMatch(choice -> !answers.contains(choice));
        }

        @Test
        void 오답에_정답과_같은_뜻의_단어는_넣지_않는다() {
            // 다른 후보가 정확히 3개 — 같은 뜻 제외가 없으면 large 가 반드시 보기에 들어간다
            List<VocabEntry> vocab = List.of(entry("big", "큰"), entry("large", "큰"), entry("cat", "고양이"),
                    entry("dog", "개"));

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            GeneratedQuiz big = quizzesOf(result).stream().filter(q -> q.answer().equals("big")).findFirst()
                    .orElseThrow();
            assertThat(big.choices()).containsExactlyInAnyOrder("big", "cat", "dog");
        }

        @Test
        void 품사가_같은_오답을_우선한다() {
            // 동사(~다) 정답에는 동사 오답이 충분하면 명사·형용사 오답을 쓰지 않는다
            List<VocabEntry> vocab = new ArrayList<>(List.of(entry("run", "달리다"), entry("eat", "먹다"),
                    entry("sing", "노래하다"), entry("walk", "걷다")));
            for (int i = 0; i < 20; i++) {
                vocab.add(entry("noun" + i, "명사" + i));
                vocab.add(entry("adj" + i, "아름다운" + i + "의"));
            }

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            GeneratedQuiz run = quizzesOf(result).stream().filter(q -> q.answer().equals("run")).findFirst()
                    .orElseThrow();
            assertThat(run.choices()).containsExactlyInAnyOrder("run", "eat", "sing", "walk");
        }

        @Test
        void 항목이_4개_미만이면_보기를_있는_만큼만_만든다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(
                    List.of(vocabChunk(1, List.of(entry("cat", "고양이"), entry("dog", "개"), entry("egg", "달걀")))),
                    Set.of(), SEED);

            assertThat(quizzesOf(result)).hasSize(3)
                    .allSatisfy(quiz -> assertThat(quiz.choices()).hasSize(3).contains(quiz.answer()));
        }

        @Test
        void 보기를_2개도_못_만들면_문항을_뺀다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, List.of(entry("cat", "고양이")))),
                    Set.of(), SEED);

            assertThat(quizzesOf(result)).isEmpty();
        }

        @Test
        void 한글_뜻이_대부분인_파일에서_한글_없는_뜻은_문항에서_뺀다() {
            // 실측: "| 2116 | protein | IG1s |" — 깨진 뜻은 문항으로도 오답으로도 쓰지 않는다
            List<VocabEntry> vocab = new ArrayList<>(entries(0, 20));
            vocab.add(entry("protein", "IG1s"));

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            assertThat(quizzesOf(result)).hasSize(20)
                    .allSatisfy(quiz -> assertThat(quiz.choices()).doesNotContain("protein"));
        }

        @Test
        void 한글_뜻이_없는_파일은_그대로_쓴다() {
            // 영영 단어장 — 뜻에 한글이 없어도 정상 항목
            List<VocabEntry> vocab = List.of(entry("abandon", "to leave behind"), entry("absent", "not present"),
                    entry("absorb", "to take in"), entry("abstract", "not concrete"));

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, vocab)), Set.of(), SEED);

            assertThat(quizzesOf(result)).hasSize(4);
        }

        @Test
        void 같은_입력이면_선택과_보기가_매번_같다() {
            List<ChunkOutcome> input = List.of(vocabChunk(1, entries(0, 500)));

            List<GeneratedQuiz> first = quizzesOf(VocabQuizAssembler.apply(input, Set.of(), SEED));
            List<GeneratedQuiz> second = quizzesOf(VocabQuizAssembler.apply(input, Set.of(), SEED));

            assertThat(first).hasSize(100);
            assertThat(second).isEqualTo(first);
        }

        @Test
        void 문항은_원문_행을_근거로_가진다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(
                    List.of(vocabChunk(1, List.of(entry("cat", "고양이"), entry("dog", "개")))), Set.of(), SEED);

            assertThat(quizzesOf(result)).first().satisfies(quiz -> {
                assertThat(quiz.evidence()).isEqualTo("| cat | 고양이 |");
                assertThat(quiz.pages()).containsExactly(3);
                assertThat(quiz.evidenceMatched()).isTrue();
            });
        }
    }

    @Nested
    class 주제와_개념 {

        @Test
        void 문항은_원래_청크의_주제와_단어_개념에_붙는다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(
                    vocabChunk(1, List.of(entry("cat", "고양이"), entry("dog", "개"))),
                    vocabChunk(2, List.of(entry("egg", "달걀"), entry("fox", "여우")))), Set.of(), SEED);

            StagedGeneration generation = new StagedGeneration(result.stream()
                    .map(o -> StagedGeneration.Topic.of(o.index(), o.title(), o.learningGoal(), "원문", o.concepts(),
                            o.kept(), o.knowledgeType()))
                    .toList());
            StagedGeneration.Topic second = generation.topics().get(1);
            assertThat(second.concepts()).extracting(StagedGeneration.TopicConcept::name)
                    .containsExactly("egg", "fox");
            assertThat(second.concepts()).extracting(StagedGeneration.TopicConcept::definition)
                    .containsExactly("달걀", "여우");
            List<QuizCommand> commands = generation.quizzes();
            QuizCommand egg = commands.stream().filter(c -> c.answer().equals("egg")).findFirst().orElseThrow();
            assertThat(egg.topicId()).isEqualTo(second.id());
            assertThat(egg.conceptId()).isEqualTo(second.concepts().get(0).id());
            // 단어→뜻 문항(fox, 네 번째)도 같은 단어 개념에 붙는다
            QuizCommand fox = commands.stream().filter(c -> c.answer().equals("여우")).findFirst().orElseThrow();
            assertThat(fox.topicId()).isEqualTo(second.id());
            assertThat(fox.conceptId()).isEqualTo(second.concepts().get(1).id());
        }

        @Test
        void 선택되지_않은_단어는_개념으로_저장하지_않는다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 3000))), Set.of(),
                    SEED);

            assertThat(result.get(0).concepts()).hasSize(100);
        }

        @Test
        void VOCAB이_아닌_청크는_그대로_둔다() {
            ChunkOutcome fact = factChunk(2, 150);

            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 500)), fact),
                    Set.of(), SEED);

            assertThat(result.get(1)).isSameAs(fact);
            assertThat(result.get(1).kept()).hasSize(150);
        }

        @Test
        void VOCAB_청크_결과는_완료_상태와_지식_유형을_유지한다() {
            List<ChunkOutcome> result = VocabQuizAssembler.apply(List.of(vocabChunk(1, entries(0, 10))), Set.of(),
                    SEED);

            assertThat(result.get(0).kept()).hasSize(10);
            assertThat(result.get(0).status()).isEqualTo(ChunkStatus.COMPLETED);
            assertThat(result.get(0).knowledgeType()).isEqualTo(KnowledgeType.VOCAB);
            assertThat(result.get(0).routeReason()).isEqualTo("단어표");
        }
    }
}
