package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Arrays;
import java.util.List;

// quiz.evidence_pages(DEV-628) — 쪽수 목록 ↔ "3,4". null 은 양쪽 모두 null(리포트 메타 없음), 빈 목록 ↔ 빈 문자열.
// 네이티브 쿼리로 컬럼을 문자열로 읽는 쪽(리포트 리더, DEV-676)도 같은 규칙을 쓰도록 toPages 를 공개한다.
@Converter
public class EvidencePagesConverter implements AttributeConverter<List<Integer>, String> {

    private static final String SEPARATOR = ",";

    /** 저장 문자열 → 쪽수 목록. null → null, 빈 문자열 → 빈 목록. */
    public static List<Integer> toPages(String column) {
        if (column == null) {
            return null;
        }
        if (column.isBlank()) {
            return List.of();
        }
        return Arrays.stream(column.split(SEPARATOR)).map(String::strip).map(Integer::valueOf).toList();
    }

    @Override
    public String convertToDatabaseColumn(List<Integer> pages) {
        if (pages == null) {
            return null;
        }
        return pages.stream().map(String::valueOf).reduce((a, b) -> a + SEPARATOR + b).orElse("");
    }

    @Override
    public List<Integer> convertToEntityAttribute(String column) {
        return toPages(column);
    }
}
