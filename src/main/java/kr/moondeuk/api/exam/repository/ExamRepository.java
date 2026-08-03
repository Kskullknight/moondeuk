package kr.moondeuk.api.exam.repository;

import kr.moondeuk.api.exam.domain.Exam;

import java.util.List;
import java.util.Optional;

public interface ExamRepository {
    Exam save(Exam exam);
    Optional<Exam> findById(String id);
    List<Exam> findByOwnerId(String ownerId);
    void deleteById(String id);
}
