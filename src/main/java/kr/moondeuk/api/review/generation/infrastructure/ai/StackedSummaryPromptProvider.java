package kr.moondeuk.api.review.generation.infrastructure.ai;

import org.springframework.stereotype.Component;

// 롤링 요약(적층) 프롬프트 — DEV-415 실험 전용.
// 특정 모델 전제 없이 작성한다 (OSS 요약 모델 5종 공용, 설계 문서 §4).
// 길이 정책: 길이 상한을 지시하지 않는다 — "개념 누락 없이 필요한 만큼만 압축"이 기본,
// 토큰 마진 초과 시에만 compressUserPrompt로 재압축한다 (설계 문서 §2).
@Component
public class StackedSummaryPromptProvider {

    public String systemPrompt() {
        return """
                당신은 학습 자료 요약 전문가입니다. 학습 자료를 시험 출제가 가능한 수준으로 요약합니다.

                규칙:
                - 원문에 등장한 개념·정의·원리·고유명사·수치를 하나도 누락하지 말 것
                - 개념 간 관계와 문서의 구조(제목 계층)를 보존할 것
                - 원문에 없는 내용을 추가하지 말 것
                - 필요한 만큼만 압축할 것 — 길이를 줄이는 것보다 개념 보존이 우선
                - 마크다운 형식으로 출력할 것
                """;
    }

    public String firstUserPrompt(String chunk1, String chunk2) {
        return """
                다음은 학습 자료의 첫 두 부분입니다. 두 부분을 합쳐 하나의 요약으로 만드세요.

                [자료 1부]
                %s

                [자료 2부]
                %s
                """.formatted(chunk1, chunk2);
    }

    public String rollingUserPrompt(String previousSummary, String nextChunk) {
        return """
                다음은 지금까지의 학습 자료 요약과, 이어지는 새 부분입니다.
                기존 요약의 개념을 유지하면서 새 부분의 내용을 통합해 갱신된 요약을 만드세요.

                [지금까지의 요약]
                %s

                [새 부분]
                %s
                """.formatted(previousSummary, nextChunk);
    }

    public String compressUserPrompt(String summary) {
        return """
                다음 요약이 길이 제한을 초과했습니다. 개념 목록은 유지하되 설명을 더 간결하게 압축하세요.

                [요약]
                %s
                """.formatted(summary);
    }
}
