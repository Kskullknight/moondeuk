package kr.moondeuk.api.review.generation.application.dto;

import java.util.List;

// 문서 전문 1회 호출로 뽑은 학습 목표 요약과 핵심 개념 목록 (DEV-417). concepts 개수가 클러스터 수 k의 상한 후보,
// learningGoal은 클러스터 생성 프롬프트에 주입하는 전역 맥락. 개념 문자열은 "개념명: 한 줄 정의" 형태를 요구하지만 그대로 보존한다.
public record ConceptExtraction(String learningGoal, List<String> concepts) {

    public ConceptExtraction {
        learningGoal = learningGoal == null ? "" : learningGoal;
        concepts = concepts == null ? List.of() : List.copyOf(concepts);
    }
}
