package kr.moondeuk.api.exam.domain;

public record AnswerFeedback(String quizId, boolean correct, String correctChoice, boolean examCompleted) {
    static AnswerFeedback of(ExamQuestion question, boolean examCompleted) {
        return new AnswerFeedback(question.getQuizId(), question.isCorrect(),
                question.getAnswer(), examCompleted);
    }
}
