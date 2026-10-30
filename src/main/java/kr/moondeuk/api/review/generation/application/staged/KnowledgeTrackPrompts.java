package kr.moondeuk.api.review.generation.application.staged;

import java.util.Map;
import java.util.Set;

// 지식 유형(트랙) 하나의 단계 프롬프트 묶음(DEV-630) — 개념 시스템·사용자, 생성 사용자, 필터 규칙 조정.
// 생성 시스템(출제 규칙 v5)·필터 시스템·전사는 트랙과 무관해 공통이다. 필터는 공통 규칙표에서 트랙과 충돌하는 규칙만
// 빼거나(excludedFilterRules, 규칙 ID) 충돌하는 부분만 고친 문구로 바꾼다(filterRuleOverrides, 규칙 ID → 규칙표 한 줄).
public record KnowledgeTrackPrompts(
        String conceptSystem,
        String conceptUser,
        String generateUser,
        Set<String> excludedFilterRules,
        Map<String, String> filterRuleOverrides
) {

    public KnowledgeTrackPrompts {
        excludedFilterRules = Set.copyOf(excludedFilterRules);
        filterRuleOverrides = Map.copyOf(filterRuleOverrides);
    }

    // 이 묶음을 기본 프롬프트에 덮어쓴다 — 트랙이 바꾸는 세 항목 외(전사·생성 시스템·필터)는 그대로
    public StagedPrompts applyTo(StagedPrompts base) {
        return new StagedPrompts(base.transcribeSystem(), base.transcribeUser(), conceptSystem, conceptUser,
                base.generateSystem(), generateUser, base.filterSystem(), base.filterUser());
    }
}
