package kr.moondeuk.api.review.quiz.application.dto;

import kr.moondeuk.api.review.quiz.domain.QuizFolder;

import java.util.List;

// 폴더 정보 + 복습 스케줄이 붙은 퀴즈 목록
public record FolderQuizzes(QuizFolder folder, List<QuizDetail> quizzes) {
}
