package kr.moondeuk.api.review.workbench.api.dto;

import java.util.List;
import java.util.Map;

// pipelines: 등록된 파이프라인 id 목록. options: 파이프라인 id → 그 파이프라인 몫의 오버라이드 (예: semantic.targetChars).
// generationModelId 생략 시 프로덕션 기본 생성 모델. totalBudget은 생략 시 stacked.quiz.total-budget.
public record StartWorkbenchRunRequest(
        String fileId,
        List<String> pipelines,
        String summaryModelId,
        String generationModelId,
        Integer totalBudget,
        Map<String, Map<String, Object>> options
) {
}
