package kr.moondeuk.api.review.quiz.domain;

// 폴더를 만든 원천 파일 하나. 폴더는 여러 소스를 묶을 수 있다(DEV-248).
public record QuizFolderSource(String fileId, SourceType sourceType) {
}
