package kr.moondeuk.api.review.generation.application.dto;

import kr.moondeuk.api.review.generation.application.dto.StackedGenerationResult.SegmentPlan;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;

import java.util.List;

// 세그먼트 배분·생성 꼬리의 결과 — 세그먼트별 문항(출처 범위 포함)과 LLM 호출 기록.
public record SegmentGeneration(List<SegmentQuizzes> segments, List<LlmCallRecord> calls) {

    // segment는 1-base. keywords는 예산 절단 후 실제 지시한 키워드, quizzes는 키워드 수로 절단된 최종 문항.
    public record SegmentQuizzes(int segment, int chunkStart, int chunkEnd, List<String> keywords,
                                 List<QuizCommand> quizzes) {

        public int quizCount() {
            return quizzes.size();
        }
    }

    // 세그먼트 순서대로 평탄화 — 출처가 필요하면 segments를 직접 본다
    public List<QuizCommand> allQuizzes() {
        return segments.stream().flatMap(segment -> segment.quizzes().stream()).toList();
    }

    public List<SegmentPlan> plans() {
        return segments.stream()
                .map(segment -> new SegmentPlan(segment.segment(), segment.chunkStart(), segment.chunkEnd(),
                        segment.keywords(), segment.quizCount()))
                .toList();
    }
}
