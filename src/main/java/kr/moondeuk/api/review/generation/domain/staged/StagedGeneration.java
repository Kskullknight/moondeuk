package kr.moondeuk.api.review.generation.domain.staged;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// 파일 하나의 단계 생성 결과 — 청크(주제) → 개념 → 유지 문항. 청크=topic, 개념=concept 으로 저장된다(DEV-626 스키마).
// 완료(COMPLETED) 청크만 topic 이 되고, quizzes 는 필터를 통과해 남은 문항(ChunkOutcome.kept).
// 주제·개념 ID 는 여기서 미리 정한다 — 퀴즈는 QuizFolder.create 가 폴더와 함께 만들므로 그 전에 topic_id·concept_id 가 있어야 한다
public record StagedGeneration(List<Topic> topics) {

    // 컬럼 길이 — topic.title varchar(100), concept.name varchar(255)
    static final int MAX_TITLE_CHARS = 100;
    static final int MAX_CONCEPT_NAME_CHARS = 255;
    private static final String SENTENCE_JOIN = "\n";

    public StagedGeneration {
        topics = List.copyOf(topics);
    }

    // seq 는 1-base 청크 번호(문서 안 순서, 실패·건너뜀 청크 자리는 비어 있을 수 있다), sourceText 는 저장할 청크 원문.
    // knowledgeType 은 route 단계가 고른 지식 유형(DEV-630) — 라우터 off 라 없으면 FACT(topic.knowledge_type NOT NULL, 기존 저장값)
    public record Topic(String id, int seq, String title, String sourceText, List<TopicConcept> concepts,
                        List<GeneratedQuiz> quizzes, KnowledgeType knowledgeType) {
        public Topic {
            concepts = List.copyOf(concepts);
            quizzes = List.copyOf(quizzes);
        }

        // 제목이 비면 학습 목표, 그것도 비면 "주제 n" — topic.title 은 NOT NULL
        public static Topic of(int seq, String title, String learningGoal, String sourceText, List<Concept> concepts,
                               List<GeneratedQuiz> quizzes) {
            return of(seq, title, learningGoal, sourceText, concepts, quizzes, null);
        }

        public static Topic of(int seq, String title, String learningGoal, String sourceText, List<Concept> concepts,
                               List<GeneratedQuiz> quizzes, KnowledgeType knowledgeType) {
            List<TopicConcept> topicConcepts = concepts.stream()
                    .map(concept -> new TopicConcept(UUID.randomUUID().toString(), concept.index(),
                            truncate(concept.name(), MAX_CONCEPT_NAME_CHARS), concept.definition()))
                    .toList();
            return new Topic(UUID.randomUUID().toString(), seq, titleOf(seq, title, learningGoal), sourceText,
                    topicConcepts, quizzes, knowledgeType == null ? KnowledgeType.FACT : knowledgeType);
        }

        // 문항의 conceptIndex(청크 안 1-base 번호) → 개념 ID, 범위 밖·번호 없음은 null
        String conceptIdOf(Integer conceptIndex) {
            if (conceptIndex == null) {
                return null;
            }
            return concepts.stream()
                    .filter(concept -> concept.index() == conceptIndex)
                    .map(TopicConcept::id)
                    .findFirst()
                    .orElse(null);
        }
    }

    // index 는 청크 안 1-base 번호(프롬프트의 [n])
    public record TopicConcept(String id, int index, String name, String definition) {
    }

    // 운영 저장 형태로 펼친다 — 청크 순 → 청크 안 문항 순. 근거를 청크 원문에서 못 찾은 문항(evidenceMatched=false, 모델이 근거를
    // 지어냈을 수 있다는 신호)은 필터 단계가 채택 전에 이미 뺐다(DEV-628 결정 2026-10-20 → DEV-652 에서 제외 시점 이동).
    // 근거 문장은 모델이 옮긴 원문, 쪽수는 EvidenceLocator 가 낸 목록(쪽 정보 없는 자료는 빈 목록)
    public List<QuizCommand> quizzes() {
        return topics.stream()
                .flatMap(topic -> topic.quizzes().stream()
                        .map(quiz -> new QuizCommand(quiz.question(), quiz.answer(), quiz.choices())
                                .withReportMeta(topic.id(), topic.conceptIdOf(quiz.conceptIndex()), quiz.evidence(),
                                        quiz.pages())))
                .toList();
    }

    // 저장할 청크 원문 — 전사본 청크는 문장 라벨(p3…)이 바뀔 때마다 <<<PAGE n>>> 를 다시 넣는다. 청킹이 구분자를 떼어 라벨로만
    // 남기기 때문이고, topic.source_text 는 구분자를 포함한다(DEV-626 스키마 — 근거 쪽수 계산이 다시 읽는다). 쪽 정보가 없는
    // 청크(md·txt)는 청크 원문 그대로
    public static String sourceTextOf(List<Fragment> sentences, String chunkText) {
        if (sentences.stream().map(Fragment::pageLabel).map(FragmentSplitter::pageNumber).allMatch(Objects::isNull)) {
            return chunkText;
        }
        List<String> lines = new ArrayList<>();
        Integer currentPage = null;
        for (Fragment sentence : sentences) {
            Integer page = FragmentSplitter.pageNumber(sentence.pageLabel());
            if (page != null && !page.equals(currentPage)) {
                lines.add(FragmentSplitter.pageMarker(page));
                currentPage = page;
            }
            lines.add(sentence.text());
        }
        return String.join(SENTENCE_JOIN, lines);
    }

    private static String titleOf(int seq, String title, String learningGoal) {
        if (title != null && !title.isBlank()) {
            return truncate(title.strip(), MAX_TITLE_CHARS);
        }
        if (learningGoal != null && !learningGoal.isBlank()) {
            return truncate(learningGoal.strip(), MAX_TITLE_CHARS);
        }
        return "주제 " + seq;
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
