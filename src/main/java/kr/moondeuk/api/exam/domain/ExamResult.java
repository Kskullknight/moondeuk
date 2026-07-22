package kr.moondeuk.api.exam.domain;

public record ExamResult(String examId, String name, int totalCount,
                         int answeredCount, int correctCount, int incorrectCount) {

    public static ExamResult from(Exam exam) {
        int totalCount = exam.getQuestions().size();
        int answeredCount = (int) exam.getQuestions().stream()
                .filter(ExamQuestion::isAnswered).count();
        int correctCount = (int) exam.getQuestions().stream()
                .filter(ExamQuestion::isCorrect).count();
        int incorrectCount = answeredCount - correctCount;
        return new ExamResult(exam.getId(), exam.getName(), totalCount,
                answeredCount, correctCount, incorrectCount);
    }
}
