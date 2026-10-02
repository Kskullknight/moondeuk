package kr.moondeuk.api.review.generation.domain;

import java.util.Locale;

// 클라이언트가 선언하는 업로드 출처(파일 계열). 이미지(촬영·앨범)는 클라에서 스캔 PDF로 변환돼 업로드되므로
// 서버는 그냥 PDF로 보고 원본이 사진인지 알 수 없다 — 이 구분은 클라이언트만 안다(DEV-571).
// 노션은 서버가 콘텐츠로 판정하므로 이 enum에 없다(emit 시 notion이 우선).
// PostHog quiz_generation_completed.source_type 계측 값의 원천.
public enum GenerationSource {
    FILE,
    IMAGE;

    // 알 수 없는/빈 값(구버전 클라는 아예 안 보냄)은 FILE로 처리 — 임의 문자열이 계측에 새지 않게 한다.
    public static GenerationSource fromNullable(String raw) {
        if (raw == null || raw.isBlank()) {
            return FILE;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return FILE;
        }
    }

    // PostHog source_type 값 — 소문자(file·image). notion 은 호출부가 따로 판정한다.
    public String analyticsValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}
