package kr.moondeuk.api.member.application.dto;

/**
 * 약관 동의 상태 조회 결과.
 *
 * @param termsAgreed    현재 버전 약관 동의 여부(저장 버전과 현재 버전의 완전 일치 계산값 — 구버전 동의자는 false)
 * @param currentVersion 현재 약관 버전(약관 시행일 문자열)
 */
public record TermsStatusResult(boolean termsAgreed, String currentVersion) {
}
