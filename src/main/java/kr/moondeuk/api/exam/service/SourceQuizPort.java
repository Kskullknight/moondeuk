package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.SourceQuiz;

import java.util.List;

public interface SourceQuizPort {
    ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds);

    record ExamSource(List<String> folderNames, List<SourceQuiz> sourceQuizzes) {}
}
