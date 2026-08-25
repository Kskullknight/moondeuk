package kr.moondeuk.api.invite.domain;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * 공유용 초대 코드 생성. 0/O, 1/I/L 등 혼동 문자를 제외한 32자 알파벳 8자리(40bit).
 */
@Component
public class InviteCodeGenerator {

    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final int LENGTH = 8;

    private final SecureRandom random = new SecureRandom();

    public String generate() {
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }
}
