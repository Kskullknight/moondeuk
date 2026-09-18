package kr.moondeuk.api.review.workbench.api.dto;

import java.util.List;
import java.util.Map;

import kr.moondeuk.api.review.workbench.domain.SplitOptions;

// slots: 실행 슬롯 목록(파이프라인 + 옵션, 최대 4) — 같은 파이프라인을 다른 옵션으로 여러 번 태울 수 있다.
// pipelines/options는 옛 형식(파이프라인 id 목록 + id별 옵션)으로, slots가 없을 때만 쓴다.
// generationModelId 생략 시 프로덕션 기본 생성 모델. totalBudget은 생략 시 stacked.quiz.total-budget.
// split: 청킹 오버라이드(모든 파이프라인 공통, 생략 시 기본값). label: 실행 메모(선택).
// transcribeModelId: pdf·ppt·pptx 텍스트 변환 모델(slots 형식에서만, 생략 시 서버 설정 모델 — md·txt 는 무시).
public record StartWorkbenchRunRequest(
        String fileId,
        List<String> pipelines,
        String summaryModelId,
        String generationModelId,
        Integer totalBudget,
        Map<String, Map<String, Object>> options,
        SplitOptions split,
        String label,
        List<SlotRequest> slots,
        String transcribeModelId
) {
    public record SlotRequest(String pipeline, Map<String, Object> options) {
    }
}
