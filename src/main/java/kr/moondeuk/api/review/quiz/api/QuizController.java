package kr.moondeuk.api.review.quiz.api;

import kr.moondeuk.api.review.quiz.api.dto.CreateQuizRequest;
import kr.moondeuk.api.review.quiz.api.dto.QuizResponse;
import kr.moondeuk.api.review.quiz.api.dto.QuizzesResponse;
import kr.moondeuk.api.review.quiz.api.dto.UpdateQuizRequest;
import kr.moondeuk.api.review.quiz.application.QuizService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/quiz-folders/{folderId}/quizzes")
@RequiredArgsConstructor
public class QuizController implements QuizApi {

    private final QuizService quizService;

    @Override
    @GetMapping
    public QuizzesResponse quizzes(@AuthenticationPrincipal Jwt jwt,
                                   @PathVariable String folderId) {
        return QuizzesResponse.from(quizService.getQuizzes(jwt.getSubject(), folderId));
    }

    @Override
    @GetMapping("/{quizId}")
    public QuizResponse quiz(@AuthenticationPrincipal Jwt jwt,
                             @PathVariable String folderId,
                             @PathVariable String quizId) {
        return QuizResponse.from(quizService.getQuiz(jwt.getSubject(), folderId, quizId));
    }

    @Override
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public QuizResponse add(@AuthenticationPrincipal Jwt jwt,
                            @PathVariable String folderId,
                            @RequestBody CreateQuizRequest request) {
        return QuizResponse.from(quizService.addQuiz(jwt.getSubject(), folderId,
                request.question(), request.answer()));
    }

    @Override
    @PatchMapping("/{quizId}")
    public QuizResponse edit(@AuthenticationPrincipal Jwt jwt,
                             @PathVariable String folderId,
                             @PathVariable String quizId,
                             @RequestBody UpdateQuizRequest request) {
        return QuizResponse.from(quizService.editQuiz(jwt.getSubject(), folderId, quizId,
                request.question(), request.answer()));
    }

    @Override
    @DeleteMapping("/{quizId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Jwt jwt,
                       @PathVariable String folderId,
                       @PathVariable String quizId) {
        quizService.deleteQuiz(jwt.getSubject(), folderId, quizId);
    }
}
