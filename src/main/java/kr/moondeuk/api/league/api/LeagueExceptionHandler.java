package kr.moondeuk.api.league.api;

import kr.moondeuk.api.league.exception.LeagueAlreadyJoinedException;
import kr.moondeuk.api.league.exception.LeagueAlreadyEndedException;
import kr.moondeuk.api.league.exception.LeagueAlreadySolvedException;
import kr.moondeuk.api.league.exception.LeagueAlreadyStartedException;
import kr.moondeuk.api.league.exception.LeagueCreatorCannotLeaveException;
import kr.moondeuk.api.league.exception.LeagueCreateLimitException;
import kr.moondeuk.api.league.exception.LeagueCreatorOwnsOriginalException;
import kr.moondeuk.api.league.exception.LeagueImportExpiredException;
import kr.moondeuk.api.league.exception.LeagueInvalidTitleException;
import kr.moondeuk.api.league.exception.LeagueInviteNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNotCreatorException;
import kr.moondeuk.api.league.exception.LeagueNotEndedException;
import kr.moondeuk.api.league.exception.LeagueFolderTooSmallException;
import kr.moondeuk.api.league.exception.LeagueInvalidElapsedException;
import kr.moondeuk.api.league.exception.LeagueInvalidNicknameException;
import kr.moondeuk.api.league.exception.LeagueInvalidPeriodException;
import kr.moondeuk.api.league.exception.LeagueNicknameTakenException;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.exception.LeagueNotParticipantException;
import kr.moondeuk.api.league.exception.LeagueNotRunningException;
import kr.moondeuk.api.league.exception.LeagueQuizAlreadyAnsweredException;
import kr.moondeuk.api.league.exception.LeagueQuizNotInLeagueException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// 리그 예외 → ProblemDetail + code(리그 v2·v3 계약 코드 표). 리그 컨트롤러에만 적용 — GlobalExceptionHandler 는 건드리지 않는다.
// 리그 밖 예외(QuizFolderNotFoundException·AdminAccessDeniedException·IllegalArgumentException)는 기존 핸들러가 맡는다.
@RestControllerAdvice(assignableTypes = {LeagueController.class, AdminLeagueController.class})
public class LeagueExceptionHandler {

    @ExceptionHandler(LeagueNotFoundException.class)
    ProblemDetail notFound(LeagueNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "LEAGUE_NOT_FOUND", e);
    }

    @ExceptionHandler(LeagueNotParticipantException.class)
    ProblemDetail notParticipant(LeagueNotParticipantException e) {
        return problem(HttpStatus.FORBIDDEN, "LEAGUE_NOT_PARTICIPANT", e);
    }

    @ExceptionHandler(LeagueInvalidPeriodException.class)
    ProblemDetail invalidPeriod(LeagueInvalidPeriodException e) {
        return problem(HttpStatus.BAD_REQUEST, "LEAGUE_INVALID_PERIOD", e);
    }

    @ExceptionHandler(LeagueInvalidNicknameException.class)
    ProblemDetail invalidNickname(LeagueInvalidNicknameException e) {
        return problem(HttpStatus.BAD_REQUEST, "LEAGUE_INVALID_NICKNAME", e);
    }

    @ExceptionHandler(LeagueInvalidElapsedException.class)
    ProblemDetail invalidElapsed(LeagueInvalidElapsedException e) {
        return problem(HttpStatus.BAD_REQUEST, "LEAGUE_INVALID_ELAPSED", e);
    }

    @ExceptionHandler(LeagueFolderTooSmallException.class)
    ProblemDetail folderTooSmall(LeagueFolderTooSmallException e) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "LEAGUE_FOLDER_TOO_SMALL", e);
        problem.setProperty("required", e.getRequired());
        problem.setProperty("actual", e.getActual());
        return problem;
    }

    @ExceptionHandler(LeagueAlreadyStartedException.class)
    ProblemDetail alreadyStarted(LeagueAlreadyStartedException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_ALREADY_STARTED", e);
    }

    @ExceptionHandler(LeagueCreatorCannotLeaveException.class)
    ProblemDetail creatorCannotLeave(LeagueCreatorCannotLeaveException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_CREATOR_CANNOT_LEAVE", e);
    }

    @ExceptionHandler(LeagueAlreadyEndedException.class)
    ProblemDetail alreadyEnded(LeagueAlreadyEndedException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_ALREADY_ENDED", e);
    }

    @ExceptionHandler(LeagueAlreadySolvedException.class)
    ProblemDetail alreadySolved(LeagueAlreadySolvedException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_ALREADY_SOLVED", e);
    }

    @ExceptionHandler(LeagueAlreadyJoinedException.class)
    ProblemDetail alreadyJoined(LeagueAlreadyJoinedException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_ALREADY_JOINED", e);
    }

    @ExceptionHandler(LeagueNicknameTakenException.class)
    ProblemDetail nicknameTaken(LeagueNicknameTakenException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_NICKNAME_TAKEN", e);
    }

    @ExceptionHandler(LeagueNotRunningException.class)
    ProblemDetail notRunning(LeagueNotRunningException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_NOT_RUNNING", e);
    }

    @ExceptionHandler(LeagueQuizNotInLeagueException.class)
    ProblemDetail quizNotInLeague(LeagueQuizNotInLeagueException e) {
        return problem(HttpStatus.NOT_FOUND, "LEAGUE_QUIZ_NOT_IN_LEAGUE", e);
    }

    @ExceptionHandler(LeagueQuizAlreadyAnsweredException.class)
    ProblemDetail quizAlreadyAnswered(LeagueQuizAlreadyAnsweredException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_QUIZ_ALREADY_ANSWERED", e);
    }

    @ExceptionHandler(LeagueInvalidTitleException.class)
    ProblemDetail invalidTitle(LeagueInvalidTitleException e) {
        return problem(HttpStatus.BAD_REQUEST, "LEAGUE_INVALID_TITLE", e);
    }

    @ExceptionHandler(LeagueCreateLimitException.class)
    ProblemDetail createLimit(LeagueCreateLimitException e) {
        ProblemDetail problem = problem(HttpStatus.CONFLICT, "LEAGUE_CREATE_LIMIT", e);
        problem.setProperty("limit", e.getLimit());
        return problem;
    }

    @ExceptionHandler(LeagueNotCreatorException.class)
    ProblemDetail notCreator(LeagueNotCreatorException e) {
        return problem(HttpStatus.FORBIDDEN, "LEAGUE_NOT_CREATOR", e);
    }

    @ExceptionHandler(LeagueInviteNotFoundException.class)
    ProblemDetail inviteNotFound(LeagueInviteNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "LEAGUE_INVITE_NOT_FOUND", e);
    }

    @ExceptionHandler(LeagueNotEndedException.class)
    ProblemDetail notEnded(LeagueNotEndedException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_NOT_ENDED", e);
    }

    @ExceptionHandler(LeagueImportExpiredException.class)
    ProblemDetail importExpired(LeagueImportExpiredException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_IMPORT_EXPIRED", e);
    }

    @ExceptionHandler(LeagueCreatorOwnsOriginalException.class)
    ProblemDetail creatorOwnsOriginal(LeagueCreatorOwnsOriginalException e) {
        return problem(HttpStatus.CONFLICT, "LEAGUE_CREATOR_OWNS_ORIGINAL", e);
    }

    static ProblemDetail problem(HttpStatus status, String code, RuntimeException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setProperty("code", code);
        return problem;
    }
}
