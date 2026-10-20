package kr.moondeuk.api.review.generation.domain.staged;

import java.util.List;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// 파일 하나의 단계 생성 결과 — 청크(주제) → 개념 → 유지 문항. 2.0 저장(DEV-626 이후)에서 청크=topic, 개념=concept 으로 옮길 구조라
// 펼치기 전 모양을 그대로 든다. 완료(COMPLETED) 청크만 topic 이 되고, quizzes 는 필터를 통과해 남은 문항(ChunkOutcome.kept)
public record StagedGeneration(List<Topic> topics) {

    public StagedGeneration {
        topics = List.copyOf(topics);
    }

    // index 는 1-base 청크 번호, text 는 청크 원문(전사본이면 쪽 구분자 없이 문장을 이은 것)
    public record Topic(int index, String text, String learningGoal, List<Concept> concepts,
                        List<GeneratedQuiz> quizzes) {
        public Topic {
            concepts = List.copyOf(concepts);
            quizzes = List.copyOf(quizzes);
        }
    }

    // 운영 저장 형태로 펼친다 — 청크 순 → 청크 안 문항 순. 근거·쪽수·개념 번호는 아직 저장하지 않는다(DEV-626·628 후속)
    public List<QuizCommand> quizzes() {
        return topics.stream()
                .flatMap(topic -> topic.quizzes().stream())
                .map(quiz -> new QuizCommand(quiz.question(), quiz.answer(), quiz.choices()))
                .toList();
    }
}
