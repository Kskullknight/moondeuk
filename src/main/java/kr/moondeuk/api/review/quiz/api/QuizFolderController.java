package kr.moondeuk.api.review.quiz.api;

import kr.moondeuk.api.review.quiz.api.dto.QuizFolderResponse;
import kr.moondeuk.api.review.quiz.api.dto.QuizFoldersResponse;
import kr.moondeuk.api.review.quiz.api.dto.UpdateQuizFolderRequest;
import kr.moondeuk.api.review.quiz.application.QuizFolderService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/quiz-folders")
@RequiredArgsConstructor
public class QuizFolderController implements QuizFolderApi {

    private final QuizFolderService folderService;

    @Override
    @GetMapping
    public QuizFoldersResponse list(@AuthenticationPrincipal Jwt jwt) {
        return QuizFoldersResponse.from(folderService.list(jwt.getSubject()));
    }

    @Override
    @GetMapping("/{folderId}")
    public QuizFoldersResponse.QuizFolderSummaryResponse get(@AuthenticationPrincipal Jwt jwt,
                                                             @PathVariable String folderId) {
        return QuizFoldersResponse.QuizFolderSummaryResponse.from(
                folderService.summary(jwt.getSubject(), folderId));
    }

    @Override
    @PatchMapping("/{folderId}")
    public QuizFolderResponse update(@AuthenticationPrincipal Jwt jwt,
                                     @PathVariable String folderId,
                                     @RequestBody UpdateQuizFolderRequest request) {
        return QuizFolderResponse.from(
                folderService.update(jwt.getSubject(), folderId, request.name(), request.active()));
    }

    @Override
    @DeleteMapping("/{folderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Jwt jwt,
                       @PathVariable String folderId) {
        folderService.delete(jwt.getSubject(), folderId);
    }
}
