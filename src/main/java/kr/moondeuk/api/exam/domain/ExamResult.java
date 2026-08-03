package kr.moondeuk.api.exam.domain;

public record ExamResult(String examId, String name, int totalCount,
                         int answeredCount, int correctCount, int incorrectCount) {

    public static ExamResult from(Exam exam) {
        int totalCount = getTotalCount(exam);
        int answeredCount = getAnsweredCount(exam);
        int correctCount = getCorrectCount(exam);
        int incorrectCount = getIncorrectCount(answeredCount, correctCount);
        return new ExamResult(exam.getId(), exam.getName(), totalCount,
                answeredCount, correctCount, incorrectCount);
    }

    private static int getTotalCount(Exam exam) {
        return exam.getQuestions().size();
    }

    private static int getCorrectCount(Exam exam) {
        return (int) exam.getQuestions().stream()
                .filter(ExamQuestion::isCorrect).count();
    }

    private static int getAnsweredCount(Exam exam) {
        return (int) exam.getQuestions().stream()
                .filter(ExamQuestion::isAnswered).count();
    }
    private static int getIncorrectCount(int answeredCount, int correctCount) {
        return answeredCount - correctCount;
    }
}
