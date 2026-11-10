package kr.moondeuk.api.review.generation.queue.application;

import java.util.Map;
import java.util.Set;

import kr.moondeuk.api.review.generation.application.staged.KnowledgeTrackPrompts;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.application.staged.StagedSettings;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// 청크의 지식 유형별 프롬프트·필터 규칙(DEV-694) — 트랙 라우터가 꺼져 있거나 유형이 없으면 현행 프롬프트 그대로(청크 러너와 같은 규칙).
// ③ 이 라우트로 정한 유형을 청크 행에 남기고, ④·⑤ 는 그 값으로 같은 트랙을 다시 고른다.
record StagedTrack(KnowledgeType knowledgeType, String reason, StagedPrompts prompts, Set<String> excludedFilterRules,
                   Map<String, String> filterRuleOverrides) {

    static StagedTrack of(StagedSettings settings, KnowledgeType knowledgeType, String reason) {
        if (settings.routing() == null || knowledgeType == null) {
            return new StagedTrack(knowledgeType, reason, settings.prompts(), Set.of(), Map.of());
        }
        KnowledgeTrackPrompts track = settings.routing().tracks().apply(knowledgeType);
        return new StagedTrack(knowledgeType, reason, track.applyTo(settings.prompts()), track.excludedFilterRules(),
                track.filterRuleOverrides());
    }

    static StagedTrack ofStored(StagedSettings settings, String knowledgeType) {
        return of(settings, knowledgeType == null ? null : KnowledgeType.valueOf(knowledgeType), null);
    }

    String knowledgeTypeName() {
        return knowledgeType == null ? null : knowledgeType.name();
    }
}
