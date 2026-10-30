package kr.moondeuk.api.review.workbench.application.concept;

import kr.moondeuk.api.review.workbench.application.pipeline.PipelineContext;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;

// 개념 파이프라인 세 갈래의 공통 슬롯 옵션 — 조각 단위·최소 길이·개념당 문항 수·구간당 추출 상한·생성 프롬프트 버전·과생성 배수·판정.
// 기본값: 단락(사용자 결정 10/14)·80자·개념당 3문항·구간당 최대 3개념·v4(운영 생성 시스템 프롬프트)·2배 과생성·판정 켬.
// overgenerate=1, verify=false 면 과생성·판정 단계가 없던 때(PR #278)와 같은 동작 — 회귀 기준선.
public record ConceptOptions(Unit fragmentUnit, int minFragmentChars, int quizzesPerConcept, int maxConceptsPerGroup,
                             String quizPrompt, int overgenerate, boolean verify) {

    public static final int DEFAULT_MIN_FRAGMENT_CHARS = 80;
    public static final int DEFAULT_QUIZZES_PER_CONCEPT = 3;
    public static final int DEFAULT_MAX_CONCEPTS_PER_GROUP = 3;
    public static final String DEFAULT_QUIZ_PROMPT = "v4";
    public static final int DEFAULT_OVERGENERATE = 2;
    public static final boolean DEFAULT_VERIFY = true;

    public ConceptOptions {
        if (minFragmentChars < 1 || quizzesPerConcept < 1 || maxConceptsPerGroup < 1 || overgenerate < 1) {
            throw new IllegalArgumentException("개념 옵션은 전부 1 이상: minFragmentChars=" + minFragmentChars
                    + ", quizzesPerConcept=" + quizzesPerConcept + ", maxConceptsPerGroup=" + maxConceptsPerGroup
                    + ", overgenerate=" + overgenerate);
        }
        if (!quizPrompt.equals("v4") && !quizPrompt.equals("v5")) {
            throw new IllegalArgumentException("quizPrompt 는 v4 또는 v5: " + quizPrompt);
        }
    }

    public ConceptOptions(Unit fragmentUnit, int minFragmentChars, int quizzesPerConcept, int maxConceptsPerGroup) {
        this(fragmentUnit, minFragmentChars, quizzesPerConcept, maxConceptsPerGroup, DEFAULT_QUIZ_PROMPT);
    }

    public ConceptOptions(Unit fragmentUnit, int minFragmentChars, int quizzesPerConcept, int maxConceptsPerGroup,
                          String quizPrompt) {
        this(fragmentUnit, minFragmentChars, quizzesPerConcept, maxConceptsPerGroup, quizPrompt, DEFAULT_OVERGENERATE,
                DEFAULT_VERIFY);
    }

    // 생성 호출에 요청하는 개념당 문항 수 — 판정·제거 뒤 quizzesPerConcept 만 남긴다
    public int generatedPerConcept() {
        return quizzesPerConcept * overgenerate;
    }

    public static ConceptOptions from(PipelineContext context) {
        return new ConceptOptions(
                Unit.from(context.stringOption("fragmentUnit", "paragraph")),
                context.intOption("minFragmentChars", DEFAULT_MIN_FRAGMENT_CHARS),
                context.intOption("quizzesPerConcept", DEFAULT_QUIZZES_PER_CONCEPT),
                context.intOption("maxConceptsPerGroup", DEFAULT_MAX_CONCEPTS_PER_GROUP),
                context.stringOption("quizPrompt", DEFAULT_QUIZ_PROMPT),
                context.intOption("overgenerate", DEFAULT_OVERGENERATE),
                context.boolOption("verify", DEFAULT_VERIFY));
    }

    public FragmentSplitter splitter() {
        return new FragmentSplitter(fragmentUnit, minFragmentChars);
    }
}
