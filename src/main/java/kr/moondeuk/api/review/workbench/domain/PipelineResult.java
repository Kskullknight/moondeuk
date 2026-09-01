package kr.moondeuk.api.review.workbench.domain;

import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;

import java.util.List;
import java.util.Map;

// 파이프라인 1회 실행의 원자료 — 모든 파이프라인이 같은 형태로 낸다 (비교의 전제).
// quizzes: 문항 + 출처(v4처럼 통째 생성이면 null). groups: 생성 단위(세그먼트·클러스터) 구성.
// steps: 모든 LLM 호출 기록. meta: 파이프라인 고유 관측값(경계 거리, 판정 기록 등) — 자유 형식.
public record PipelineResult(
        List<GeneratedQuiz> quizzes,
        List<Group> groups,
        List<LlmCallRecord> steps,
        Map<String, Object> meta
) {

    public record GeneratedQuiz(String question, String answer, List<String> choices, Provenance provenance) {
    }

    // index는 1-base. [chunkStart, chunkEnd)는 0-base 청크 범위. weight/reason은 LLM 중요도(없으면 0/null),
    // allocated는 코드가 배분한 문항 수, quizCount는 절단 후 실제 생성 수.
    public record Group(int index, int chunkStart, int chunkEnd, int weight, String reason, int allocated,
                        int quizCount) {
    }
}
