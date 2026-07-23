package kr.moondeuk.api.exam.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.exam.controller.dto.*;
import kr.moondeuk.api.exam.domain.Exam;
import kr.moondeuk.api.exam.service.CurrentMemberProvider;
import kr.moondeuk.api.exam.service.ExamService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "모의시험", description = "선택한 폴더의 퀴즈를 스냅샷·셔플해 모의시험을 만들고 풀이·채점한다")
@RestController
@RequestMapping("/api/exams")
@RequiredArgsConstructor
public class ExamController {
    private final ExamService examService;
    private final CurrentMemberProvider currentMember;

    @Operation(summary = "모의시험 생성",
            description = "선택한 폴더들의 활성 퀴즈를 스냅샷해 문제 순서를 셔플한 새 시험을 만든다. 생성 시점 이후 원본 퀴즈가 바뀌어도 시험에는 영향 없음.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "시험 생성됨", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "폴더 미선택 또는 출제할 퀴즈 없음")
    })
    @PostMapping
    public ResponseEntity<ExamSessionResponse> create(@RequestBody CreateExamRequest request) {
        Exam exam = examService.createExam(currentMember.currentMemberId(), request.folderIds());
        return ResponseEntity.status(HttpStatus.CREATED).body(ExamSessionResponse.from(exam));
    }

    @Operation(summary = "내 시험 목록 조회",
            description = "현재 회원이 만든 시험을 요약(진행 상태·풀이 진척 포함)으로 조회한다.")
    @ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true)
    @GetMapping
    public List<ExamSummaryResponse> list() {
        return examService.listExams(currentMember.currentMemberId())
                .stream().map(ExamSummaryResponse::from).toList();
    }

    @Operation(summary = "시험 세션 조회",
            description = "문제 목록을 포함한 시험 세션을 조회한다. 답한 문항에만 내 선택·정오·정답이 실리고, 미답 문항엔 정답을 내려주지 않는다(재진입 복원용).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "시험이 없거나 내 시험이 아님")
    })
    @GetMapping("/{id}")
    public ExamSessionResponse get(@PathVariable String id) {
        return ExamSessionResponse.from(examService.getExam(currentMember.currentMemberId(), id));
    }

    @Operation(summary = "시험 결과 조회",
            description = "현재 시점 기준 채점 결과를 조회한다. 완료 전에도 호출 가능(진행 중 스코어).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "시험이 없거나 내 시험이 아님")
    })
    @GetMapping("/{id}/result")
    public ExamResultResponse result(@PathVariable String id) {
        return ExamResultResponse.from(examService.getResult(currentMember.currentMemberId(), id));
    }

    @Operation(summary = "모의고사 복습",
            description = "완료된 시험의 문항별 상세(문제·보기·내 선택·정답·정오)를 조회한다. 전체/틀린 문항 필터는 클라이언트에서 correct로 거른다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "시험이 없거나 내 시험이 아님"),
            @ApiResponse(responseCode = "409", description = "아직 완료되지 않은 시험")
    })
    @GetMapping("/{id}/review")
    public ExamReviewResponse review(@PathVariable String id) {
        return ExamReviewResponse.from(examService.getReview(currentMember.currentMemberId(), id));
    }

    @Operation(summary = "답안 제출",
            description = "문항에 선택지를 기록하고 즉시 정오·정답을 반환한다. 한 번 답한 문항은 잠겨 변경 불가. 마지막 문항에 답하면 시험이 자동 완료되며 examCompleted로 표시된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "정오·정답·완료 여부 피드백", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "보기에 없는 선택지 또는 null"),
            @ApiResponse(responseCode = "404", description = "시험 또는 문항을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "이미 답한 문항(잠금) 또는 완료된 시험")
    })
    @PatchMapping("/{id}/answers")
    public AnswerFeedbackResponse submitAnswer(@PathVariable String id, @RequestBody SubmitAnswerRequest request) {
        return AnswerFeedbackResponse.from(
                examService.submitAnswer(currentMember.currentMemberId(), id, request.quizId(), request.selectedChoice()));
    }

    @Operation(summary = "시험 다시 풀기",
            description = "모든 답안을 지우고 IN_PROGRESS로 되돌린다. 문제 구성·순서는 유지된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "초기화된 세션", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "시험이 없거나 내 시험이 아님")
    })
    @PostMapping("/{id}/restart")
    public ExamSessionResponse restart(@PathVariable String id) {
        return ExamSessionResponse.from(examService.restartExam(currentMember.currentMemberId(), id));
    }

    @Operation(summary = "시험 삭제")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제됨"),
            @ApiResponse(responseCode = "404", description = "시험이 없거나 내 시험이 아님")
    })
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        examService.deleteExam(currentMember.currentMemberId(), id);
    }
}
