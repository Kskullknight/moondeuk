package kr.moondeuk.api.review.generation.domain.staged;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.ChunkStatus;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// VOCAB 파일 단위 선택·템플릿 문항(DEV-658) — 청크 러너가 VOCAB 청크에 담아 둔 단어 항목(ChunkOutcome.vocab)을 파일 전체에서 모아
// LIMIT 개를 문서 순서 기준 균등 간격으로 고르고(앞쪽 알파벳 쏠림 방지), 고른 단어마다 객관식 문항을 만든다. LLM 호출 없음.
// - 방향은 선택 순번으로 번갈아 — 짝수 번째는 "뜻 → 단어", 홀수 번째는 "단어 → 뜻". 문구는 방향마다 여러 개 중 seed 로 고른다
//   ("영어로 하면?" 은 단어가 영문일 때만).
// - 같은 단어(대소문자 무시)는 처음 나온 것 하나만 센다. excludedTerms 에 든 단어는 고르지 않는다(재생성 때 이미 받은 단어 — 후속).
// - 오답은 같은 파일의 다른 단어(이번에 고르지 않은 단어 포함) 또는 그 뜻 — 뜻이 정답과 다르고 보기끼리도 뜻이 겹치지 않는 것. 품사(뜻 어미로 추정)가 같은 단어를 먼저,
//   그 안에서 길이가 비슷한 단어를 먼저 쓴다. 보기가 2개(정답 + 오답 1)도 안 되면 그 단어는 문항·개념에서 뺀다.
// - 고른 단어만 그 청크의 개념이 되고(name=단어, definition=뜻), 문항은 원래 청크(주제)에 붙는다. 필터 판정은 없다(전부 유지).
// - 한글 뜻이 대부분인 파일에서 한글 없는 뜻은 깨진 항목으로 보고 뺀다(withoutBrokenMeanings).
// - seed 가 같고 입력이 같으면 선택·보기 순서가 같다. VOCAB 이 아니거나 완료되지 않은 청크는 그대로 돌려준다.
public final class VocabQuizAssembler {

    public static final int LIMIT = 100;
    static final int CHOICES = 4;
    // 길이 차이가 이 안이면 같은 정도로 비슷하다고 본다 — 오답이 매번 같은 몇 단어로 몰리지 않게
    static final int LENGTH_TOLERANCE = 2;
    static final double HANGUL_MAJORITY = 0.8;
    // 뜻 → 단어 문구. ENGLISH_FORM 은 단어가 영문일 때만, %2$s 는 뜻 뒤 목적격 조사(을/를)
    private static final List<String> MEANING_TO_WORD_FORMS = List.of("뜻이 '%1$s'인 단어는?", "'%1$s'에 해당하는 단어는?");
    private static final String ENGLISH_FORM = "'%1$s'%2$s 영어로 하면?";
    // 단어 → 뜻 문구 — 영단어 뒤 은/는 은 읽는 소리를 몰라 조사를 쓰지 않는 문구만
    private static final List<String> WORD_TO_MEANING_FORMS = List.of("'%s'의 뜻은?", "'%s', 무슨 뜻일까?");
    private static final Pattern LATIN_TERM = Pattern.compile("^[A-Za-z][A-Za-z .'\\-]*$");

    private VocabQuizAssembler() {
    }

    public static List<ChunkOutcome> apply(List<ChunkOutcome> outcomes, Set<String> excludedTerms, long seed) {
        List<Owned> pool = withoutBrokenMeanings(dedupe(outcomes));
        if (pool.isEmpty()) {
            return outcomes;
        }
        Set<String> excluded = keysOf(excludedTerms);
        List<Owned> candidates = pool.stream().filter(owned -> !excluded.contains(key(owned.entry().term()))).toList();
        List<Owned> selected = evenly(candidates, LIMIT);

        Random random = new Random(seed);
        List<VocabEntry> distractorPool = pool.stream().map(Owned::entry).toList();
        Map<Integer, List<Built>> byChunk = new LinkedHashMap<>();
        for (int i = 0; i < selected.size(); i++) {
            Owned owned = selected.get(i);
            Built built = i % 2 == 0 ? meaningToWord(owned.entry(), distractorPool, random)
                    : wordToMeaning(owned.entry(), distractorPool, random);
            if (built.choices().size() < 2) {
                continue;
            }
            byChunk.computeIfAbsent(owned.chunkIndex(), k -> new ArrayList<>()).add(built);
        }

        List<ChunkOutcome> result = new ArrayList<>(outcomes.size());
        for (ChunkOutcome outcome : outcomes) {
            result.add(isVocab(outcome) ? withQuizzes(outcome, byChunk.getOrDefault(outcome.index(), List.of()))
                    : outcome);
        }
        return result;
    }

    // 파일마다 고정 시드 — 같은 파일을 다시 돌리면 같은 선택·보기(운영 경로와 트랙 비교가 같은 값을 쓴다)
    public static long seedOf(String fileId) {
        return fileId == null ? 0L : fileId.hashCode();
    }

    // 항목 목록에서 excludedTerms 를 빼고 limit 개를 균등 간격으로 — 같은 단어는 처음 것 하나만
    public static List<VocabEntry> select(List<VocabEntry> entries, Set<String> excludedTerms, int limit) {
        Set<String> excluded = keysOf(excludedTerms);
        Map<String, VocabEntry> unique = new LinkedHashMap<>();
        for (VocabEntry entry : entries) {
            unique.putIfAbsent(key(entry.term()), entry);
        }
        List<VocabEntry> candidates = unique.values().stream()
                .filter(entry -> !excluded.contains(key(entry.term())))
                .toList();
        return evenly(candidates, limit);
    }

    // n 개 중 limit 개 — i 번째는 floor(i·n/limit) 위치. n ≤ limit 이면 전부
    private static <T> List<T> evenly(List<T> items, int limit) {
        int n = items.size();
        if (n <= limit) {
            return items;
        }
        List<T> picked = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            picked.add(items.get((int) ((long) i * n / limit)));
        }
        return picked;
    }

    private static ChunkOutcome withQuizzes(ChunkOutcome outcome, List<Built> built) {
        List<Concept> concepts = new ArrayList<>(built.size());
        List<GeneratedQuiz> quizzes = new ArrayList<>(built.size());
        for (int i = 0; i < built.size(); i++) {
            VocabEntry entry = built.get(i).entry();
            concepts.add(new Concept(i + 1, entry.term(), entry.meaning()));
            quizzes.add(new GeneratedQuiz(built.get(i).question(), built.get(i).answer(), built.get(i).choices(),
                    i + 1, false, entry.evidence(), entry.pages(), entry.evidenceMatched()));
        }
        return new ChunkOutcome(outcome.index(), outcome.status(), outcome.stage(), outcome.error(), outcome.title(),
                outcome.learningGoal(), concepts, quizzes, outcome.dropped(), List.of(), outcome.calls(),
                outcome.durationMs(), outcome.knowledgeType(), outcome.routeReason(), outcome.vocab());
    }

    /** 문항 방향 — 뜻을 주고 단어 고르기 / 단어를 주고 뜻 고르기. */
    public enum Direction { MEANING_TO_WORD, WORD_TO_MEANING }

    // 단어 하나의 문항을 방향을 정해 만든다(DEV-634 재생성 — 약점 단어는 이전과 반대 방향). 오답은 pool 의 다른 단어·뜻
    public static Built build(VocabEntry answer, List<VocabEntry> pool, Direction direction, Random random) {
        return direction == Direction.MEANING_TO_WORD ? meaningToWord(answer, pool, random)
                : wordToMeaning(answer, pool, random);
    }

    // 이전 문항의 방향 — 단어→뜻 문구는 모두 "'단어'" 로 시작한다(WORD_TO_MEANING_FORMS). 그 외(뜻→단어 문구)는 MEANING_TO_WORD
    public static Direction directionOf(String question, String term) {
        return question != null && term != null && question.startsWith("'" + term + "'")
                ? Direction.WORD_TO_MEANING : Direction.MEANING_TO_WORD;
    }

    // 뜻을 주고 단어를 고른다 — 오답은 다른 단어(뜻이 정답과 같은 단어 제외)
    private static Built meaningToWord(VocabEntry answer, List<VocabEntry> pool, Random random) {
        List<String> forms = new ArrayList<>(MEANING_TO_WORD_FORMS);
        if (LATIN_TERM.matcher(answer.term()).matches()) {
            forms.add(ENGLISH_FORM);
        }
        String question = forms.get(random.nextInt(forms.size())).formatted(answer.meaning(),
                objectParticle(answer.meaning()));
        List<String> choices = choicesOf(answer, pool, random, VocabEntry::term);
        return new Built(answer, question, answer.term(), choices);
    }

    // 단어를 주고 뜻을 고른다 — 오답은 다른 단어의 뜻(정답과 같은 뜻·서로 겹치는 뜻 제외)
    private static Built wordToMeaning(VocabEntry answer, List<VocabEntry> pool, Random random) {
        String question = WORD_TO_MEANING_FORMS.get(random.nextInt(WORD_TO_MEANING_FORMS.size()))
                .formatted(answer.term());
        List<String> choices = choicesOf(answer, pool, random, VocabEntry::meaning);
        return new Built(answer, question, answer.meaning(), choices);
    }

    // 정답 + 오답 최대 CHOICES-1 개(정답이 맨 앞 — 보기 순서는 저장할 때 섞인다). option 은 보기로 보일 값(단어 또는 뜻).
    // 후보는 정답과 다른 단어 중 뜻이 정답과 다른 것 — 품사가 같은 것 먼저, 그 안에서 보기 길이가 비슷한 것 먼저.
    // 같은 뜻(공백 무시)이 보기에 두 번 들어가지 않게 고른 뜻을 기억한다
    private static List<String> choicesOf(VocabEntry answer, List<VocabEntry> pool, Random random,
                                          Function<VocabEntry, String> option) {
        String answerKey = key(answer.term());
        String answerMeaning = normalizeMeaning(answer.meaning());
        PartOfSpeech answerPos = PartOfSpeech.of(answer.meaning());
        int answerLength = option.apply(answer).length();

        List<VocabEntry> candidates = new ArrayList<>();
        for (VocabEntry entry : pool) {
            if (!key(entry.term()).equals(answerKey) && !normalizeMeaning(entry.meaning()).equals(answerMeaning)) {
                candidates.add(entry);
            }
        }
        Collections.shuffle(candidates, random);
        candidates.sort(Comparator
                .comparingInt((VocabEntry entry) -> PartOfSpeech.of(entry.meaning()) == answerPos ? 0 : 1)
                .thenComparingInt(entry -> Math.min(Math.abs(option.apply(entry).length() - answerLength),
                        LENGTH_TOLERANCE)));

        List<String> choices = new ArrayList<>(CHOICES);
        Set<String> usedMeanings = new HashSet<>();
        choices.add(option.apply(answer));
        usedMeanings.add(answerMeaning);
        for (int i = 0; i < candidates.size() && choices.size() < CHOICES; i++) {
            VocabEntry candidate = candidates.get(i);
            if (usedMeanings.add(normalizeMeaning(candidate.meaning()))) {
                choices.add(option.apply(candidate));
            }
        }
        return choices;
    }

    // 목적격 조사 — 뜻의 마지막 한글 음절에 받침이 있으면 "을", 없으면 "를". 한글이 없으면 "을(를)"
    static String objectParticle(String word) {
        for (int i = word.length() - 1; i >= 0; i--) {
            char c = word.charAt(i);
            if (c >= '가' && c <= '힣') {
                return (c - '가') % 28 == 0 ? "를" : "을";
            }
        }
        return "을(를)";
    }

    // 파일 전체 VOCAB 항목을 문서 순서대로 — 같은 단어는 처음 것 하나만
    private static List<Owned> dedupe(List<ChunkOutcome> outcomes) {
        Map<String, Owned> unique = new LinkedHashMap<>();
        for (ChunkOutcome outcome : outcomes) {
            if (!isVocab(outcome)) {
                continue;
            }
            for (VocabEntry entry : outcome.vocab()) {
                unique.putIfAbsent(key(entry.term()), new Owned(outcome.index(), entry));
            }
        }
        return List.copyOf(unique.values());
    }

    // 한글 뜻이 HANGUL_MAJORITY 이상인 단어장에서 한글 없는 뜻(실측 "protein | IG1s")은 전사가 깨진 것으로 보고 문항·오답에서 뺀다.
    // 영영 단어장처럼 한글 뜻이 드물면 그대로 둔다
    private static List<Owned> withoutBrokenMeanings(List<Owned> pool) {
        long hangul = pool.stream().filter(owned -> VocabParser.hasHangul(owned.entry().meaning())).count();
        if (pool.isEmpty() || hangul < pool.size() * HANGUL_MAJORITY) {
            return pool;
        }
        return pool.stream().filter(owned -> VocabParser.hasHangul(owned.entry().meaning())).toList();
    }

    private static boolean isVocab(ChunkOutcome outcome) {
        return outcome != null && outcome.knowledgeType() == KnowledgeType.VOCAB
                && outcome.status() == ChunkStatus.COMPLETED;
    }

    private static Set<String> keysOf(Set<String> terms) {
        return terms == null ? Set.of() : terms.stream().map(VocabQuizAssembler::key).collect(Collectors.toSet());
    }

    private static String key(String term) {
        return term.strip().toLowerCase(Locale.ROOT);
    }

    private static String normalizeMeaning(String meaning) {
        return meaning.replaceAll("\\s+", "");
    }

    private record Owned(int chunkIndex, VocabEntry entry) {
    }

    /** 템플릿 문항 하나 — choices 는 정답이 맨 앞(보기 순서는 저장할 때 섞인다). 보기가 2개 미만이면 호출 측이 버린다. */
    public record Built(VocabEntry entry, String question, String answer, List<String> choices) {
    }

    // 뜻의 첫 풀이(쉼표·세미콜론·슬래시 앞) 어미로 품사를 대강 가른다 — 한국어 뜻 기준, 그 밖은 NOUN
    enum PartOfSpeech {
        VERB, ADJECTIVE, NOUN;

        private static final List<String> ADJECTIVE_ENDINGS = List.of("의", "한", "운", "인", "은", "는", "른", "된", "던");

        static PartOfSpeech of(String meaning) {
            String first = meaning.split("[,;/·]")[0].strip().replaceAll("[\\s.!?)\\]]+$", "");
            if (first.endsWith("다")) {
                return VERB;
            }
            return ADJECTIVE_ENDINGS.stream().anyMatch(first::endsWith) ? ADJECTIVE : NOUN;
        }
    }
}
