package kr.moondeuk.api.review.generation.application.regenerate;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.Topic;

import java.util.List;
import java.util.Map;

/**
 * DEV-634 약점 재생성 계획 — {@link WeakConceptAnalyzer} 가 리포트 창의 풀이로 만들고 주제별로 생성기에 넘긴다.
 *
 * @param targetCount N — 재생성 직전 폴더의 활성·개념 있는 퀴즈 수(기록·로그용 — 배분 상한이 아니다, §F-1 개정)
 * @param weakCount   W — 약점 개념 수(VOCAB 약점 단어 포함)
 * @param weakSlots   약점 개념 배정 합(LLM 주제만)
 * @param normalSlots 정상 개념 배정 합(LLM 주제만)
 * @param vocabSeats  VOCAB 주제 자리 합(활성·개념 있는 퀴즈 수) — 배분기 밖
 * @param topics      생성할 주제들(배정된 개념이 없는 주제는 빠진다, VOCAB 은 이전 문항이 있으면 남는다)
 */
public record RegenerationPlan(int targetCount, int weakCount, int weakSlots, int normalSlots, int vocabSeats,
                               List<TopicPlan> topics) {

    public RegenerationPlan {
        topics = List.copyOf(topics);
    }

    /**
     * 약점 개념 하나의 학습 기록 — 리포트 창 안 그 개념의 마지막 오답 1건.
     *
     * @param correctAnswer  풀이 당시 정답(퀴즈 보기 중 answer_number)
     * @param selectedChoice 학습자가 고른 보기 원문. null 은 "모르겠어요"(고른 보기 없음).
     *                       퀴즈가 뒤에 수정돼 지금 보기에 없는 문자열이어도 그대로 둔다
     */
    public record LearningRecord(String conceptId, String conceptName, String previousQuestion, String correctAnswer,
                                 String selectedChoice) {
    }

    /**
     * 주제 하나의 생성 계획.
     *
     * @param topicConcepts             주제의 개념 행 전부(VOCAB 이 파싱 실패 시 항목 원천·기존 단어 판별에 쓴다)
     * @param weak                      배정이 있는 약점 개념(배정 0 은 빠진다 — 프롬프트에 올라가지 않는다). VOCAB 은 약점 단어 전부
     * @param normal                    배정이 있는 정상 개념. VOCAB 은 약점 아닌 단어 전부(남은 자리 2순위 후보)
     * @param records                   weak 개념들의 학습 기록
     * @param slots                     conceptId → 배정 문항 수(weak·normal 만, VOCAB 은 빈 맵)
     * @param previousQuestionsByConcept conceptId → 지금 폴더의 활성 퀴즈 질문들(재사용 금지 안내용)
     * @param previousActiveCount       이 주제의 활성·개념 있는 퀴즈 수 — VOCAB 은 이 자리 수만큼 다시 채운다
     */
    public record TopicPlan(Topic topic, List<Concept> topicConcepts, List<Concept> weak, List<Concept> normal,
                            List<LearningRecord> records, Map<String, Integer> slots,
                            Map<String, List<String>> previousQuestionsByConcept, int previousActiveCount) {

        public TopicPlan {
            topicConcepts = List.copyOf(topicConcepts);
            weak = List.copyOf(weak);
            normal = List.copyOf(normal);
            records = List.copyOf(records);
            slots = Map.copyOf(slots);
            previousQuestionsByConcept = Map.copyOf(previousQuestionsByConcept);
        }

        public int slotOf(String conceptId) {
            return slots.getOrDefault(conceptId, 0);
        }
    }

    /** 주제 하나의 생성 결과 — newConcepts 는 VOCAB 이 새로 출제한 단어의 개념 행(그 외 트랙은 빈 목록). */
    public record TopicResult(List<QuizCommand> quizzes, List<Concept> newConcepts) {

        public TopicResult {
            quizzes = List.copyOf(quizzes);
            newConcepts = List.copyOf(newConcepts);
        }

        public static TopicResult empty() {
            return new TopicResult(List.of(), List.of());
        }
    }
}
