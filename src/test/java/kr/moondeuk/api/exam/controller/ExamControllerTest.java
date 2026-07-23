package kr.moondeuk.api.exam.controller;

import tools.jackson.databind.ObjectMapper;
import kr.moondeuk.api.exam.domain.*;
import kr.moondeuk.api.exam.exception.EmptyExamCreationException;
import kr.moondeuk.api.exam.exception.ExamNotCompletedException;
import kr.moondeuk.api.exam.exception.InvalidChoiceException;
import kr.moondeuk.api.exam.exception.QuestionAlreadyAnsweredException;
import kr.moondeuk.api.exam.service.CurrentMemberProvider;
import kr.moondeuk.api.exam.service.ExamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = ExamController.class)
@AutoConfigureMockMvc(addFilters = false) // 슬라이스 테스트는 필터 없이 컨트롤러 계약만 검증 (보안 실배선은 ExamAuthIntegrationTest)
class ExamControllerTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    @MockitoBean ExamService examService;
    @MockitoBean CurrentMemberProvider currentMember;

    @BeforeEach
    void setUp() {
        given(currentMember.currentMemberId()).willReturn("owner-1");
    }

    private Exam exam() {
        return Exam.create("owner-1", 1, "CS 정리 모의고사",
                List.of(new SourceQuiz("q1", "질문", List.of("보기 A", "보기 B"), "보기 A", "출처")),
                new DefaultShuffler());
    }

    @Test
    void 모의고사_생성_201과_세션반환() throws Exception {
        given(examService.createExam(eq("owner-1"), any())).willReturn(exam());

        mvc.perform(post("/api/exams")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(om.writeValueAsString(java.util.Map.of("folderIds", List.of("f1")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("CS 정리 모의고사"))
                .andExpect(jsonPath("$.questions[0].id").value("q1"))
                .andExpect(jsonPath("$.questions[0].choices[0]").value("보기 A"))
                .andExpect(jsonPath("$.questions[0].choices[1]").value("보기 B"))
                .andExpect(jsonPath("$.questions[0].answer").doesNotExist()) // 부정 방지: answer 미노출
                .andExpect(jsonPath("$.answeredCount").value(0));
    }

    @Test
    void 빈폴더_생성_400() throws Exception {
        willThrow(new EmptyExamCreationException()).given(examService).createExam(any(), any());

        mvc.perform(post("/api/exams")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"folderIds\":[\"f1\"]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 목록조회_200() throws Exception {
        given(examService.listExams("owner-1")).willReturn(List.of(exam()));

        mvc.perform(get("/api/exams"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("CS 정리 모의고사"))
                .andExpect(jsonPath("$[0].totalCount").value(1))
                .andExpect(jsonPath("$[0].status").value("IN_PROGRESS"));
    }

    @Test
    void 상세조회_200() throws Exception {
        given(examService.getExam("owner-1", "e1")).willReturn(exam());
        mvc.perform(get("/api/exams/e1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[0].id").value("q1"))
                .andExpect(jsonPath("$.questions[0].answer").doesNotExist()); // 부정 방지: 재개 응답도 answer 미노출
    }

    @Test
    void 결과조회_200() throws Exception {
        given(examService.getResult("owner-1", "e1"))
                .willReturn(new kr.moondeuk.api.exam.domain.ExamResult("e1", "이름", 2, 2, 2, 0));
        mvc.perform(get("/api/exams/e1/result"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correctCount").value(2))
                .andExpect(jsonPath("$.incorrectCount").value(0));
    }

    @Test
    void 답안제출_200과_피드백() throws Exception {
        given(examService.submitAnswer("owner-1", "e1", "q1", "보기 A"))
                .willReturn(new AnswerFeedback("q1", true, "보기 A", false));

        mvc.perform(patch("/api/exams/e1/answers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quizId\":\"q1\",\"selectedChoice\":\"보기 A\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correct").value(true))
                .andExpect(jsonPath("$.correctChoice").value("보기 A"))
                .andExpect(jsonPath("$.examCompleted").value(false));
    }

    @Test
    void 이미_답한_문항_답안제출_409() throws Exception {
        willThrow(new QuestionAlreadyAnsweredException("q1"))
                .given(examService).submitAnswer("owner-1", "e1", "q1", "보기 A");

        mvc.perform(patch("/api/exams/e1/answers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quizId\":\"q1\",\"selectedChoice\":\"보기 A\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void 보기에_없는_선택지_답안제출_400() throws Exception {
        willThrow(new InvalidChoiceException("q1", "없는 보기"))
                .given(examService).submitAnswer("owner-1", "e1", "q1", "없는 보기");

        mvc.perform(patch("/api/exams/e1/answers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quizId\":\"q1\",\"selectedChoice\":\"없는 보기\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 세션조회_답한_문항만_선택과_정답이_실린다() throws Exception {
        Exam exam = exam(); // 문항 q1, 정답 "보기 A"
        exam.answer("q1", "보기 B"); // 오답 — 1문항이라 자동완료돼도 조회는 가능
        given(examService.getExam("owner-1", "e1")).willReturn(exam);

        mvc.perform(get("/api/exams/e1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[0].selectedChoice").value("보기 B"))
                .andExpect(jsonPath("$.questions[0].correct").value(false))
                .andExpect(jsonPath("$.questions[0].correctChoice").value("보기 A"));
    }

    @Test
    void 세션조회_미답_문항엔_정답이_없다() throws Exception {
        given(examService.getExam("owner-1", "e1")).willReturn(exam());

        mvc.perform(get("/api/exams/e1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[0].selectedChoice").doesNotExist())
                .andExpect(jsonPath("$.questions[0].correct").doesNotExist())
                .andExpect(jsonPath("$.questions[0].correctChoice").doesNotExist());
    }

    @Test
    void 재시작_200과_세션() throws Exception {
        given(examService.restartExam("owner-1", "e1")).willReturn(exam());
        mvc.perform(post("/api/exams/e1/restart"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answeredCount").value(0))
                .andExpect(jsonPath("$.questions[0].answer").doesNotExist()); // 부정 방지: 재시작 응답도 answer 미노출
    }

    @Test
    void 삭제_204() throws Exception {
        mvc.perform(delete("/api/exams/e1"))
                .andExpect(status().isNoContent());
    }

    @Test
    void 복습조회_200_문항별_선택과_정답() throws Exception {
        Exam exam = exam(); // q1 정답 "보기 A"
        exam.answer("q1", "보기 B");
        given(examService.getReview("owner-1", "e1")).willReturn(exam);

        mvc.perform(get("/api/exams/e1/review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.questions[0].selectedChoice").value("보기 B"))
                .andExpect(jsonPath("$.questions[0].correctChoice").value("보기 A"))
                .andExpect(jsonPath("$.questions[0].correct").value(false));
    }

    @Test
    void 미완료_시험_복습조회_409() throws Exception {
        willThrow(new ExamNotCompletedException("e1")).given(examService).getReview("owner-1", "e1");
        mvc.perform(get("/api/exams/e1/review")).andExpect(status().isConflict());
    }
}
