package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.AnswerFeedback;
import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamNaming;
import kr.moondeuk.api.exam.domain.ExamResult;
import kr.moondeuk.api.exam.domain.Shuffler;
import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.exception.ExamNotFoundException;
import kr.moondeuk.api.exam.exception.ExamNotCompletedException;
import kr.moondeuk.api.exam.repository.ExamRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional
@RequiredArgsConstructor
public class ExamService {
    private final ExamRepository examRepository;
    private final SourceQuizPort sourceQuizPort;
    private final Shuffler shuffler;

    public Exam createExam(String ownerId, List<String> folderIds) {
        validate(folderIds);
        SourceQuizPort.ExamSource examSource = sourceQuizPort.fetchActiveQuizzes(ownerId, folderIds);
        String examName = ExamNaming.generate(examSource.folderNames());
        Exam exam = Exam.create(ownerId, examSource.folderNames().size(), examName, examSource.sourceQuizzes(), shuffler);
        return examRepository.save(exam);
    }

    private static void validate(List<String> folderIds) {
        if (folderIds == null || folderIds.isEmpty()) {
            throw new EmptyExamCreationException();
        }
    }

    @Transactional(readOnly = true)
    public List<Exam> listExams(String ownerId) {
        return examRepository.findByOwnerId(ownerId);
    }

    @Transactional(readOnly = true)
    public Exam getExam(String ownerId, String examId) {
        return findExamOwnedBy(ownerId, examId);
    }

    @Transactional(readOnly = true)
    public ExamResult getResult(String ownerId, String examId) {
        return ExamResult.from(findExamOwnedBy(ownerId, examId));
    }

    @Transactional(readOnly = true)
    public Exam getReview(String ownerId, String examId) {
        Exam exam = findExamOwnedBy(ownerId, examId);
        validateCompleted(exam);
        return exam;
    }

    private static void validateCompleted(Exam exam) {
        if (!exam.isCompleted()) {
            throw new ExamNotCompletedException(exam.getId());
        }
    }

    public AnswerFeedback submitAnswer(String ownerId, String examId, String quizId, String selectedChoice) {
        Exam exam = findExamOwnedBy(ownerId, examId);
        AnswerFeedback feedback = exam.answer(quizId, selectedChoice);
        examRepository.save(exam);
        return feedback;
    }

    public Exam restartExam(String ownerId, String examId) {
        Exam exam = findExamOwnedBy(ownerId, examId);
        exam.restart();
        return examRepository.save(exam);
    }

    public void deleteExam(String ownerId, String examId) {
        Exam exam = findExamOwnedBy(ownerId, examId);
        examRepository.deleteById(exam.getId());
    }

    private Exam findExamOwnedBy(String ownerId, String examId) {
        Exam exam = examRepository.findById(examId)
                .orElseThrow(() -> new ExamNotFoundException(examId));
        if (!exam.getOwnerId().equals(ownerId)) {
            throw new ExamNotFoundException(examId);
        }
        return exam;
    }
}
