package kr.moondeuk.api.review.generation.domain;

import java.util.List;

// 객관식 보기를 봐야만 풀리는 "전제 표현" 감지 규칙 (DEV-268).
// 예: "다음 중 옳은 것은?" 처럼 보기 의존형·부정형·지시형 문항은 회상 학습에 맞지 않는다.
// 프롬프트에서 1차로 차단하되, 여기서 감지해 로그로 누수율을 계측한다.
// 로그 계측 단계이므로 드롭하지 않는다 — 오탐 비용이 낮아 표현을 넉넉히 포함한다.
public final class McqPremisePolicy {

    private McqPremisePolicy() {
    }

    // 보기 의존형("다음 중 ~것은")·부정형("옳지 않은")·지시형("고르시오") 전제 표현.
    private static final List<String> BANNED_PHRASES = List.of(
            "다음 중", "보기 중", "아래 중",
            "옳은 것", "옳지 않은 것", "올바른 것", "올바르지 않은 것",
            "알맞은 것", "알맞지 않은 것", "적절한 것", "적절하지 않은 것",
            "맞는 것", "틀린 것", "아닌 것", "해당하는 것", "해당하지 않는 것",
            "고르시오", "고르세요", "고르면", "고른 것", "골라"
    );

    // 질문에 포함된 전제 표현을 모두 돌려준다 (없으면 빈 리스트).
    public static List<String> findPremisePhrases(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        // 공백을 한 칸으로 정규화해 "다음  중" 같은 변형도 매칭한다.
        String normalized = question.replaceAll("\\s+", " ");
        return BANNED_PHRASES.stream()
                .filter(normalized::contains)
                .toList();
    }

    public static boolean isPremiseDependent(String question) {
        return !findPremisePhrases(question).isEmpty();
    }
}
