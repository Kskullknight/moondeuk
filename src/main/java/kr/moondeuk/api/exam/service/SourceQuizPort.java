package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.QuizSnapshot;

import java.util.List;

public interface SourceQuizPort {
    ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds);

    record ExamSource(List<String> folderNames, List<QuizSnapshot> snapshots) {}
}
