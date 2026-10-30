package kr.moondeuk.api.review.generation.application.staged;

import java.util.function.Function;

import kr.moondeuk.api.review.topic.domain.KnowledgeType;

// 청크 러너의 트랙 라우팅 설정(DEV-630) — route 프롬프트와 트랙별 묶음. 러너에 null 을 넘기면 라우터 off(현행 동작 그대로).
public record TrackRouting(String routeSystem, String routeUser, Function<KnowledgeType, KnowledgeTrackPrompts> tracks) {

    public static TrackRouting from(TrackPromptDefaults defaults) {
        return new TrackRouting(defaults.routeSystem(), defaults.routeUser(), defaults::of);
    }
}
