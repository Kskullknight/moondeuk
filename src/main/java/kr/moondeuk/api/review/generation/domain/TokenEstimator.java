package kr.moondeuk.api.review.generation.domain;

// 휴리스틱 토큰 추정 — ASCII 4자/토큰, 비ASCII(한글 등) 2자/토큰.
// DEV-414 초안의 HeuristicTokenCounter와 동일 계수. 입력 마진 검사와 비용 리포트에 쓴다.
public final class TokenEstimator {

    private static final int ASCII_CHARS_PER_TOKEN = 4;
    private static final int NON_ASCII_CHARS_PER_TOKEN = 2;

    private TokenEstimator() {
    }

    public static int estimateTokens(String text) {
        int ascii = 0;
        int nonAscii = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 128) {
                ascii++;
            } else {
                nonAscii++;
            }
        }
        return ceilDiv(ascii, ASCII_CHARS_PER_TOKEN) + ceilDiv(nonAscii, NON_ASCII_CHARS_PER_TOKEN);
    }

    // 요약 출력 하드캡 = 목표 문자 수 × 1.5토큰 (하한 512) — 한국어 최악 토크나이저(Nova 실측 1자 ≈ 1.3토큰)
    // 기준으로도 목표 길이 요약은 잘리지 않고, 목표를 크게 초과하는 폭주만 차단한다.
    public static int summaryOutputCap(int targetChars) {
        return Math.max(512, targetChars * 3 / 2);
    }

    private static int ceilDiv(int amount, int perToken) {
        return (amount + perToken - 1) / perToken;
    }
}
