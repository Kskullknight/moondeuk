package kr.moondeuk.api.review.generation.application.staged;

import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 필터 사용자 프롬프트의 규칙표를 트랙에 맞게 조정한다(DEV-630). 줄 단위로만 다룬다 — 규칙표 줄은 "Q4. …"처럼 "ID. "로,
// 판정 방법의 보충 설명 줄은 "- Q4 는 …"처럼 "- ID "로 시작한다(staged-filter-user.st 형식).
// 제외: 그 ID 의 규칙표 줄과 보충 설명 줄을 지운다. 교체: 규칙표 줄만 주어진 한 줄로 바꾸고 보충 설명은 둔다.
// 조정이 없거나 없는 ID 면 원문과 바이트까지 같다(줄 구분자 보존) — 라우터 off 동작이 현행과 같아야 하기 때문.
final class FilterRules {

    private static final Pattern RULE_LINE = Pattern.compile("^([A-Z][0-9]+)\\. ");
    private static final Pattern GUIDE_LINE = Pattern.compile("^- ([A-Z][0-9]+) ");

    private FilterRules() {
    }

    static String apply(String template, Set<String> excluded, Map<String, String> overrides) {
        if (excluded.isEmpty() && overrides.isEmpty()) {
            return template;
        }
        StringBuilder out = new StringBuilder(template.length());
        int start = 0;
        while (start < template.length()) {
            int newline = template.indexOf('\n', start);
            int end = newline < 0 ? template.length() : newline + 1;
            String line = template.substring(start, end);
            String body = newline < 0 ? line : line.substring(0, line.length() - 1);
            String ruleId = idOf(RULE_LINE, body);
            String guideId = idOf(GUIDE_LINE, body);
            if (ruleId != null && excluded.contains(ruleId) || guideId != null && excluded.contains(guideId)) {
                // 지운다
            } else if (ruleId != null && overrides.containsKey(ruleId)) {
                out.append(overrides.get(ruleId)).append(newline < 0 ? "" : "\n");
            } else {
                out.append(line);
            }
            start = end;
        }
        return out.toString();
    }

    private static String idOf(Pattern pattern, String line) {
        Matcher matcher = pattern.matcher(line);
        return matcher.find() ? matcher.group(1) : null;
    }
}
