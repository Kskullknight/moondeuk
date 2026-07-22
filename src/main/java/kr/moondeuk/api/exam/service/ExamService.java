package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.domain.ExamNaming;
import kr.moondeuk.api.exam.domain.ExamResult;
import kr.moondeuk.api.exam.domain.Shuffler;
import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.exception.ExamNotFoundException;
import kr.moondeuk.api.exam.repository.ExamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional
public class ExamService {
    private final ExamRepository examRepository;
    private final SourceQuizPort sourceQuizPort;
    private final Shuffler shuffler;

    public ExamService(ExamRepository examRepository, SourceQuizPort sourceQuizPort, Shuffler shuffler) {
        this.examRepository = examRepository;
        this.sourceQuizPort = sourceQuizPort;
        this.shuffler = shuffler;
    }

    public Exam createExam(String ownerId, List<String> folderIds) {
        if (folderIds == null || folderIds.isEmpty()) {
            throw new EmptyExamCreationException();
        }
        SourceQuizPort.ExamSource source = sourceQuizPort.fetchActiveQuizzes(ownerId, folderIds);
        String name = ExamNaming.generate(source.folderNames());
        Exam exam = Exam.create(ownerId, source.folderNames().size(), name, source.snapshots(), shuffler);
        return examRepository.save(exam);
    }

    @Transactional(readOnly = true)
    public List<Exam> listExams(String ownerId) {
        return examRepository.findByOwnerId(ownerId);
    }

    @Transactional(readOnly = true)
    public Exam getExam(String ownerId, String examId) {
        return loadOwned(ownerId, examId);
    }

    public ExamResult completeExam(String ownerId, String examId) {
        Exam exam = loadOwned(ownerId, examId);
        ExamResult result = exam.complete();
        examRepository.save(exam);
        return result;
    }

    @Transactional(readOnly = true)
    public ExamResult getResult(String ownerId, String examId) {
        return ExamResult.from(loadOwned(ownerId, examId));
    }

    public void submitAnswer(String ownerId, String examId, String quizId, String selectedChoice) {
        Exam exam = loadOwned(ownerId, examId);
        exam.answer(quizId, selectedChoice);
        examRepository.save(exam);
    }

    public Exam restartExam(String ownerId, String examId) {
        Exam exam = loadOwned(ownerId, examId);
        exam.restart();
        return examRepository.save(exam);
    }

    public void deleteExam(String ownerId, String examId) {
        Exam exam = loadOwned(ownerId, examId);
        examRepository.deleteById(exam.getId());
    }

    Exam loadOwned(String ownerId, String examId) {
        Exam exam = examRepository.findById(examId)
                .orElseThrow(() -> new ExamNotFoundException(examId));
        if (!exam.getOwnerId().equals(ownerId)) {
            throw new ExamNotFoundException(examId); // 소유권 격리 (존재 노출 방지)
        }
        return exam;
    }
}
