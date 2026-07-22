package kr.moondeuk.api.exam.controller;

import kr.moondeuk.api.exam.controller.dto.*;
import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.service.CurrentMemberProvider;
import kr.moondeuk.api.exam.service.ExamService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/exams")
public class ExamController {
    private final ExamService examService;
    private final CurrentMemberProvider currentMember;

    public ExamController(ExamService examService, CurrentMemberProvider currentMember) {
        this.examService = examService;
        this.currentMember = currentMember;
    }

    @PostMapping
    public ResponseEntity<ExamSessionResponse> create(@RequestBody CreateExamRequest request) {
        Exam exam = examService.createExam(currentMember.currentMemberId(), request.folderIds());
        return ResponseEntity.status(HttpStatus.CREATED).body(ExamSessionResponse.from(exam));
    }

    @GetMapping
    public List<ExamSummaryResponse> list() {
        return examService.listExams(currentMember.currentMemberId())
                .stream().map(ExamSummaryResponse::from).toList();
    }

    @GetMapping("/{id}")
    public ExamSessionResponse get(@PathVariable String id) {
        return ExamSessionResponse.from(examService.getExam(currentMember.currentMemberId(), id));
    }

    @PostMapping("/{id}/complete")
    public ExamResultResponse complete(@PathVariable String id) {
        return ExamResultResponse.from(examService.completeExam(currentMember.currentMemberId(), id));
    }

    @GetMapping("/{id}/result")
    public ExamResultResponse result(@PathVariable String id) {
        return ExamResultResponse.from(examService.getResult(currentMember.currentMemberId(), id));
    }

    @PatchMapping("/{id}/answers")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void submitAnswer(@PathVariable String id, @RequestBody SubmitAnswerRequest request) {
        examService.submitAnswer(currentMember.currentMemberId(), id, request.quizId(), request.selectedChoice());
    }

    @PostMapping("/{id}/restart")
    public ExamSessionResponse restart(@PathVariable String id) {
        return ExamSessionResponse.from(examService.restartExam(currentMember.currentMemberId(), id));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        examService.deleteExam(currentMember.currentMemberId(), id);
    }
}
