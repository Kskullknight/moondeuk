package kr.moondeuk.api.review.quiz.repository;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Arrays;
import java.util.List;

// quiz.evidence_pages(DEV-628) — 쪽수 목록 ↔ "3,4". null 은 양쪽 모두 null(리포트 메타 없음), 빈 목록 ↔ 빈 문자열.
@Converter
class EvidencePagesConverter implements AttributeConverter<List<Integer>, String> {

    private static final String SEPARATOR = ",";

    @Override
    public String convertToDatabaseColumn(List<Integer> pages) {
        if (pages == null) {
            return null;
        }
        return pages.stream().map(String::valueOf).reduce((a, b) -> a + SEPARATOR + b).orElse("");
    }

    @Override
    public List<Integer> convertToEntityAttribute(String column) {
        if (column == null) {
            return null;
        }
        if (column.isBlank()) {
            return List.of();
        }
        return Arrays.stream(column.split(SEPARATOR)).map(String::strip).map(Integer::valueOf).toList();
    }
}
