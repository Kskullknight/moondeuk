package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.generation.application.GenerationModels;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicPlan;
import kr.moondeuk.api.review.generation.application.regenerate.RegenerationPlan.TopicResult;
import kr.moondeuk.api.review.generation.application.staged.KnowledgeTrackPrompts;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner;
import kr.moondeuk.api.review.generation.application.staged.StagedChunkRunner.GenerateFilterResult;
import kr.moondeuk.api.review.generation.application.staged.StagedModels;
import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPromptDefaults;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.application.staged.TrackPromptDefaults;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DEV-634 주제 하나의 재생성 — 저장된 원문(topic.source_text)과 개념으로 단계 생성의 생성 → 필터만 다시 돈다(전사·청킹·개념 단계 없음).
 *
 * <ul>
 *   <li>LLM 트랙: 약점 묶음(개념당 6문항 요청·필터 뒤 2개 유지, 학습 기록 suffix)과 정상 묶음(3문항 요청·1개 유지, 이전 문항 suffix)을
 *       각각 부른다(비어 있으면 생략). 묶음은 {@link StagedChunkRunner#GENERATE_BATCH_CONCEPTS} 개씩 잘라 묶음마다 1..n 으로 다시
 *       번호를 매기고 그 묶음 개념의 기록만 suffix 에 싣는다 — 생성 프롬프트 [n] 과 suffix [n] 이 같은 개념을 가리킨다.</li>
 *   <li>돌아온 문항은 conceptIndex 로 개념에 붙이고(범위 밖·없음은 버림) 개념별로 배정(slots)만큼만 남긴다.</li>
 *   <li>VOCAB 트랙: LLM 없이 {@link VocabRegenerationBuilder}.</li>
 * </ul>
 * 문장(근거 쪽수 찾기용)은 문장 분할만 한다 — 경계 판정(임베딩)이 필요 없어 SentenceChunker 를 거치지 않는다.
 * 문장으로 못 자르는 원문은 빈 목록으로 진행한다(근거 미매칭 문항은 필터가 뺀다). LLM 예외는 그대로 전파한다.
 */
@Component
public class RegenerationTopicGenerator {

    // 과생성은 유지 수의 3배 — 필터(규칙 판정·근거 매칭·개념당 상한)가 깎아도 유지 수를 채울 여유
    static final int OVERGENERATION_FACTOR = 3;
    static final int WEAK_KEEP = 2;
    static final int WEAK_PER_CONCEPT = WEAK_KEEP * OVERGENERATION_FACTOR;
    static final int NORMAL_KEEP = 1;
    static final int NORMAL_PER_CONCEPT = NORMAL_KEEP * OVERGENERATION_FACTOR;

    private final StagedChunkRunner chunkRunner;
    private final StagedPromptDefaults promptDefaults;
    private final TrackPromptDefaults trackPromptDefaults;
    private final GenerationModels generationModels;
    private final String weakTemplate;
    private final String normalTemplate;

    public RegenerationTopicGenerator(StagedChunkRunner chunkRunner, StagedPromptDefaults promptDefaults,
                                      TrackPromptDefaults trackPromptDefaults, GenerationModels generationModels,
                                      @Value("classpath:prompts/staged-regenerate-weak-user.st") Resource weakResource,
                                      @Value("classpath:prompts/staged-regenerate-normal-user.st") Resource normalResource) {
        this.chunkRunner = chunkRunner;
        this.promptDefaults = promptDefaults;
        this.trackPromptDefaults = trackPromptDefaults;
        this.generationModels = generationModels;
        this.weakTemplate = read(weakResource);
        this.normalTemplate = read(normalResource);
    }

    public TopicResult generate(TopicPlan plan, String seed) {
        Topic topic = plan.topic();
        List<Fragment> sentences = sentencesOf(topic.getSourceText());
        if (topic.getKnowledgeType() == KnowledgeType.VOCAB) {
            return VocabRegenerationBuilder.build(plan, sentences, seed);
        }
        KnowledgeType type = topic.getKnowledgeType() == null ? KnowledgeType.PROCESS : topic.getKnowledgeType();
        KnowledgeTrackPrompts track = trackPromptDefaults.of(type);
        Group group = new Group(plan, sentences, track, track.applyTo(promptDefaults.defaults()),
                new StagedModels(null, null, null, null).resolve(null, generationModels.generation()));
        List<QuizCommand> quizzes = new ArrayList<>();
        quizzes.addAll(generateGroup(group, plan.weak(), true));
        quizzes.addAll(generateGroup(group, plan.normal(), false));
        return new TopicResult(quizzes, List.of());
    }

    /** 근거 위치 찾기용 문장 — 비었거나 문장이 없으면 빈 목록. */
    public static List<Fragment> sentencesOf(String sourceText) {
        if (sourceText == null || sourceText.isBlank()) {
            return List.of();
        }
        int minChars = StagedOptions.defaults().chunk().minFragmentChars();
        return new FragmentSplitter(FragmentSplitter.Unit.SENTENCE, minChars).split(List.of(Chunk.of(sourceText)));
    }

    private record Group(TopicPlan plan, List<Fragment> sentences, KnowledgeTrackPrompts track, StagedPrompts base,
                         StagedModels models) {
    }

    private List<QuizCommand> generateGroup(Group group, List<Concept> concepts, boolean weak) {
        List<QuizCommand> quizzes = new ArrayList<>();
        int step = StagedChunkRunner.GENERATE_BATCH_CONCEPTS;
        for (int from = 0; from < concepts.size(); from += step) {
            List<Concept> slice = concepts.subList(from, Math.min(concepts.size(), from + step));
            quizzes.addAll(generateSlice(group, slice, weak));
        }
        return quizzes;
    }

    private List<QuizCommand> generateSlice(Group group, List<Concept> slice, boolean weak) {
        TopicPlan plan = group.plan();
        List<ChunkOutcome.Concept> bundle = new ArrayList<>(slice.size());
        Map<String, List<String>> questionsByName = new HashMap<>();
        for (int i = 0; i < slice.size(); i++) {
            Concept concept = slice.get(i);
            bundle.add(new ChunkOutcome.Concept(i + 1, concept.getName(), concept.getDefinition()));
            questionsByName.put(concept.getName(),
                    plan.previousQuestionsByConcept().getOrDefault(concept.getId(), List.of()));
        }
        String suffix = weak ? RegenerationPromptBuilder.weakSuffix(weakTemplate, bundle, plan.records())
                : RegenerationPromptBuilder.normalSuffix(normalTemplate, bundle, questionsByName);
        StagedPrompts prompts = RegenerationPromptBuilder.withGenerateSuffix(group.base(), suffix);
        GenerateFilterResult result = chunkRunner.generateAndFilter(plan.topic().getSourceText(), group.sentences(),
                bundle, prompts, group.models(), weak ? WEAK_PER_CONCEPT : NORMAL_PER_CONCEPT,
                weak ? WEAK_KEEP : NORMAL_KEEP, group.track().excludedFilterRules(),
                group.track().filterRuleOverrides(), plan.topic().getSeq());

        List<QuizCommand> quizzes = new ArrayList<>();
        Map<String, Integer> taken = new HashMap<>();
        for (GeneratedQuiz quiz : result.kept()) {
            Integer index = quiz.conceptIndex();
            if (index == null || index < 1 || index > slice.size()) {
                continue;
            }
            Concept concept = slice.get(index - 1);
            if (taken.getOrDefault(concept.getId(), 0) >= plan.slotOf(concept.getId())) {
                continue;
            }
            QuizCommand command = new QuizCommand(quiz.question(), quiz.answer(), quiz.choices())
                    .withReportMeta(plan.topic().getId(), concept.getId(), quiz.evidence(), quiz.pages());
            if (!command.isValid() || !command.hasValidChoices()) {
                continue;
            }
            taken.merge(concept.getId(), 1, Integer::sum);
            quizzes.add(command);
        }
        return quizzes;
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("재생성 프롬프트 템플릿을 읽을 수 없습니다: " + resource, e);
        }
    }
}
