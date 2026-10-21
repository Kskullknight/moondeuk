package kr.moondeuk.api.support;

import org.springframework.core.io.DefaultResourceLoader;

import kr.moondeuk.api.review.generation.application.staged.TrackPromptDefaults;

// 실제 classpath 템플릿으로 트랙별 단계 프롬프트 묶음을 만드는 테스트 팩토리 (StagedPromptsSupport 와 같은 방식)
public final class TrackPromptsSupport {

    private TrackPromptsSupport() {
    }

    public static TrackPromptDefaults realDefaults() {
        return new TrackPromptDefaults(new DefaultResourceLoader());
    }
}
