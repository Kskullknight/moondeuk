package kr.moondeuk.api.review.generation.application.staged;

import java.util.Map;

// 단계 파이프라인 프롬프트의 {name} 단순 치환 — StringTemplate 을 쓰지 않는다. 프롬프트는 콘솔 textarea 로 자유 편집돼 요청에
// 실려 오므로 JSON 예시 같은 임의의 중괄호가 섞일 수 있고, 모르는 {…} 는 그대로 둬야 한다. 같은 키가 여러 번 나오면 모두 바꾼다.
// 사용자가 자리표시자를 지웠으면 치환할 곳이 없을 뿐 예외는 내지 않는다(호출은 그대로 나간다).
public final class PromptText {

    private PromptText() {
    }

    public static String render(String template, Map<String, String> values) {
        if (template == null) {
            return "";
        }
        String rendered = template;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String value = entry.getValue() == null ? "" : entry.getValue();
            rendered = rendered.replace("{" + entry.getKey() + "}", value);
        }
        return rendered;
    }
}
