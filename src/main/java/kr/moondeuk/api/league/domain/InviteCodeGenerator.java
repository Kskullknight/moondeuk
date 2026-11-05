package kr.moondeuk.api.league.domain;

import java.util.Locale;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/**
 * 초대 코드(리그 v3): 대문자·숫자 6자리, 헷갈리는 0·O·1·I 제외. 전역 유일 — 이미 쓰인 코드면 다시 뽑는다.
 */
public class InviteCodeGenerator {
    public static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    public static final int LENGTH = 6;
    public static final int MAX_ATTEMPTS = 10;

    private final RandomGenerator random;

    public InviteCodeGenerator(RandomGenerator random) {
        this.random = random;
    }

    public String next() {
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    // taken 이 거짓인 코드를 돌려준다. MAX_ATTEMPTS 번 모두 겹치면 예외(32^6 ≈ 10억 공간이라 사실상 일어나지 않는다).
    public String issue(Predicate<String> taken) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            String code = next();
            if (!taken.test(code)) {
                return code;
            }
        }
        throw new IllegalStateException("초대 코드를 " + MAX_ATTEMPTS + "번 연속 겹쳐 발급하지 못했습니다.");
    }

    // 조회용 정규화 — 앞뒤 공백 제거·대문자(대소문자 무시)
    public static String normalize(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }
}
