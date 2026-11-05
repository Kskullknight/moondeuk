package kr.moondeuk.api.league.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.league.api.dto.AnswerLeagueQuizRequest;
import kr.moondeuk.api.league.api.dto.AnswerLeagueQuizResponse;
import kr.moondeuk.api.league.api.dto.CreateMemberLeagueRequest;
import kr.moondeuk.api.league.api.dto.CreateMemberLeagueResponse;
import kr.moondeuk.api.league.api.dto.ImportLeagueResponse;
import kr.moondeuk.api.league.api.dto.JoinLeagueRequest;
import kr.moondeuk.api.league.api.dto.JoinLeagueResponse;
import kr.moondeuk.api.league.api.dto.LeagueDetailResponse;
import kr.moondeuk.api.league.api.dto.LeagueRankingResponse;
import kr.moondeuk.api.league.api.dto.LeagueRemainingQuizzesResponse;
import kr.moondeuk.api.league.api.dto.LeaguesResponse;
import kr.moondeuk.api.league.application.LeagueAnswerService;
import kr.moondeuk.api.league.application.LeagueCreationService;
import kr.moondeuk.api.league.application.LeagueImportService;
import kr.moondeuk.api.league.application.LeagueParticipationService;
import kr.moondeuk.api.league.application.LeagueQueryService;
import kr.moondeuk.api.league.application.LeagueRemainingService;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "리그", description = "같은 문제집을 여러 사용자가 기간 안에 풀어 정답률·풀이 시간으로 겨루는 리그(DEV-668 v2·v3) — "
        + "목록·상세·개설·취소·초대 코드·참가·남은 문제·채점·순위·퀴즈 가져가기")
@RestController
@RequestMapping("/api/leagues")
@RequiredArgsConstructor
public class LeagueController {
    private final LeagueQueryService queryService;
    private final LeagueParticipationService participationService;
    private final LeagueRemainingService remainingService;
    private final LeagueAnswerService answerService;
    private final LeagueCreationService creationService;
    private final LeagueImportService importService;

    @Operation(summary = "사용자 리그 개설", description = "folder.fileIds: 개설 = 퀴즈 생성 시작. 평소 생성(POST /api/reviews)과 같은 경로로 과금·공정 사용을 "
            + "적용하고, 리그는 PREPARING 으로 먼저 생긴다. 생성 성공 → READY(시각으로 UPCOMING…), 실패 → CANCELED. "
            + "startNow=true 면 생성 성공 시각이 시작 시각(곧바로 RUNNING), 종료 1시간 전까지 못 끝나면 CANCELED. "
            + "folder.folderId: 내 기존 문제집을 리그 문제집으로 복사해 생성·크레딧 없이 곧바로 READY(jobId 없음, startNow 면 즉시 RUNNING). "
            + "개설자는 nickname 으로 자동 첫 참가자. 공개·CODE 모두 초대 코드(6자리)를 발급한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "{leagueId, jobId, inviteCode} — folderId 로 열면 jobId 없음"),
            @ApiResponse(responseCode = "400", description = "LEAGUE_INVALID_TITLE · LEAGUE_INVALID_PERIOD · LEAGUE_INVALID_NICKNAME · "
                    + "LEAGUE_FOLDER_TOO_SMALL(folderId 활성 문항 0개) · folderId/fileIds 둘 다 또는 둘 다 없음 · 생성 요청 오류(기존)"),
            @ApiResponse(responseCode = "403", description = "INSUFFICIENT_CREDIT 등 생성 경로 기존 코드 · 남의 문제집(folderId)"),
            @ApiResponse(responseCode = "404", description = "folderId 가 없음·삭제됨·리그 문제집"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_CREATE_LIMIT · 생성 경로 기존 코드(LLM_INPUT_TOKENS_MISSING 등)")})
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CreateMemberLeagueResponse create(@AuthenticationPrincipal Jwt jwt, @RequestBody CreateMemberLeagueRequest request) {
        CreateMemberLeagueRequest.Folder folder = request.folder();
        String folderId = folder == null || folder.folderId() == null || folder.folderId().isBlank() ? null
                : folder.folderId().trim();
        boolean hasFiles = folder != null && folder.fileIds() != null && !folder.fileIds().isEmpty();
        if (folderId != null && hasFiles) {
            throw new IllegalArgumentException("folder 는 folderId 와 fileIds 중 하나만 보내야 합니다.");
        }
        LeagueCreationService.Created created = creationService.create(jwt.getSubject(),
                new LeagueCreationService.CreateCommand(request.title(), Boolean.TRUE.equals(request.startNow()),
                        request.startsAt(), request.endsAt(), joinModeOf(request.joinMode()), request.nickname(),
                        folder == null ? null : folder.fileIds(),
                        GenerationSource.fromNullable(folder == null ? null : folder.sourceType()), folderId));
        return new CreateMemberLeagueResponse(created.leagueId(), created.jobId(), created.inviteCode());
    }

    // null 은 서비스가 400 으로 막는다. 알 수 없는 값은 400(IllegalArgumentException → 기존 핸들러)
    private static LeagueJoinMode joinModeOf(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LeagueJoinMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("joinMode 는 PUBLIC 또는 CODE 여야 합니다: " + raw);
        }
    }

    @Operation(summary = "사용자 리그 취소", description = "개설자만, 시작 전(PREPARING·UPCOMING)만. 리그 문제집은 내 문제집(일반)으로 옮겨지고 "
            + "그때 복습 카드가 생긴다. 이미 취소된 리그는 204(멱등).")
    @ApiResponses({
            @ApiResponse(responseCode = "204"),
            @ApiResponse(responseCode = "403", description = "LEAGUE_NOT_CREATOR"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_ALREADY_STARTED")})
    @DeleteMapping("/{leagueId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId) {
        creationService.cancel(leagueId, jwt.getSubject());
    }

    @Operation(summary = "초대 코드 미리보기", description = "참가 전 리그 정보(LeagueItem). 코드는 대소문자 무시. 진행 중 사용자 리그도 보여준다. 없는 코드·취소·종료 리그는 404.")
    @ApiResponses({@ApiResponse(responseCode = "200"), @ApiResponse(responseCode = "404", description = "LEAGUE_INVITE_NOT_FOUND")})
    @GetMapping("/invites/{code}")
    public LeaguesResponse.Item invite(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return LeaguesResponse.Item.from(queryService.invite(code, jwt.getSubject()));
    }

    @Operation(summary = "초대 코드로 참가", description = "CODE·PUBLIC 리그 모두 코드로 참가할 수 있다. 규칙은 id 참가와 같다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201"),
            @ApiResponse(responseCode = "400", description = "LEAGUE_INVALID_NICKNAME"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_INVITE_NOT_FOUND"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_ALREADY_STARTED · LEAGUE_ALREADY_JOINED · LEAGUE_NICKNAME_TAKEN")})
    @PostMapping("/invites/{code}/join")
    @ResponseStatus(HttpStatus.CREATED)
    public JoinLeagueResponse joinByCode(@AuthenticationPrincipal Jwt jwt, @PathVariable String code,
                                         @RequestBody JoinLeagueRequest request) {
        LeagueParticipationService.JoinResult result = participationService.joinByCode(code, jwt.getSubject(), request.nickname());
        return new JoinLeagueResponse(result.leagueId(), result.nickname());
    }

    @Operation(summary = "퀴즈 가져가기", description = "참가자(개설자 포함)만, 끝난 리그에서 종료 후 30일 안. 리그 문제집을 원본 파일까지 복사해 "
            + "내 일반 문제집(이름 = 리그 제목)으로 만들고 복습 카드를 새로 초기화한다. 멱등 — 이미 가져간 폴더가 살아 있으면 그 id(created=false). "
            + "기존 문제집(folder.folderId)으로 연 리그의 개설자는 원본이 있어 가져갈 수 없다(409 LEAGUE_CREATOR_OWNS_ORIGINAL).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "{folderId, created}"),
            @ApiResponse(responseCode = "403", description = "LEAGUE_NOT_PARTICIPANT"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_CREATOR_OWNS_ORIGINAL · LEAGUE_NOT_ENDED · LEAGUE_IMPORT_EXPIRED")})
    @PostMapping("/{leagueId}/import")
    public ImportLeagueResponse importQuizzes(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId) {
        LeagueImportService.ImportResult result = importService.importQuizzes(leagueId, jwt.getSubject());
        return new ImportLeagueResponse(result.folderId(), result.created());
    }

    @Operation(summary = "리그 목록", description = "노출 규칙(v3): 운영·PUBLIC 의 UPCOMING·RUNNING 전부, 내가 연 PREPARING, "
            + "CODE 는 참가·개설한 것만, 종료는 내가 참가했고 종료 후 30일 안의 것만, CANCELED 제외. 시작 오름차순. "
            + "joinable = 참가 가능(시작 전, 사용자 리그는 진행 중도)이고 미참가. 내 진행(solvedCount·correctCount·totalElapsedMs)·내 정답률·상위 % 는 실시간.")
    @GetMapping
    public LeaguesResponse list(@AuthenticationPrincipal Jwt jwt) {
        return LeaguesResponse.from(queryService.list(jwt.getSubject()));
    }

    @Operation(summary = "리그 상세", description = "목록 항목 + 폴더명·내 순위(미참가 null)·우승자(종료 후만). CANCELED 는 개설자에게만, 그 외 404.")
    @ApiResponses({@ApiResponse(responseCode = "200"), @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND")})
    @GetMapping("/{leagueId}")
    public LeagueDetailResponse detail(@AuthenticationPrincipal Jwt jwt,
                                       @Parameter(description = "리그 ID") @PathVariable String leagueId) {
        return LeagueDetailResponse.from(queryService.detail(leagueId, jwt.getSubject()), jwt.getSubject());
    }

    @Operation(summary = "리그 참가", description = "운영 리그는 시작 전(PREPARING·UPCOMING)에만, 사용자 리그는 진행 중(RUNNING)에도. 리그용 닉네임은 리그 내 유일(대소문자 무시). "
            + "CODE 리그는 초대 코드로만 참가 — id 로는 404 LEAGUE_NOT_FOUND.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "참가 완료"),
            @ApiResponse(responseCode = "400", description = "LEAGUE_INVALID_NICKNAME"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_ALREADY_STARTED · LEAGUE_ALREADY_JOINED · LEAGUE_NICKNAME_TAKEN")})
    @PostMapping("/{leagueId}/join")
    @ResponseStatus(HttpStatus.CREATED)
    public JoinLeagueResponse join(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId,
                                   @RequestBody JoinLeagueRequest request) {
        LeagueParticipationService.JoinResult result = participationService.join(leagueId, jwt.getSubject(), request.nickname());
        return new JoinLeagueResponse(result.leagueId(), result.nickname());
    }

    @Operation(summary = "리그 나가기", description = "시작 전·진행 중에, 한 문제도 안 푼 참가자만 나갈 수 있다. 참가 행만 지워 참가할 수 있는 상태면 다시 참가할 수 있다. "
            + "개설자는 나갈 수 없다(시작 전엔 리그 취소).")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "나감"),
            @ApiResponse(responseCode = "403", description = "LEAGUE_NOT_PARTICIPANT"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND — 없는·취소된 리그"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_CREATOR_CANNOT_LEAVE · LEAGUE_ALREADY_ENDED · LEAGUE_ALREADY_SOLVED")})
    @PostMapping("/{leagueId}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId) {
        participationService.leave(leagueId, jwt.getSubject());
    }

    @Operation(summary = "남은 문제", description = "리그 폴더 문항 중 내가 아직 안 푼 것을 폴더 순서로(정답 미포함) + 내 진행. "
            + "하루 배정 없이 리그 기간 내 전체가 열린다. 앱 리그 세션 진입 시 1회 받아 연속으로 푼다. 진행 중이 아니면 빈 목록(200).")
    @ApiResponses({
            @ApiResponse(responseCode = "200"),
            @ApiResponse(responseCode = "403", description = "LEAGUE_NOT_PARTICIPANT"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND")})
    @GetMapping("/{leagueId}/quizzes/remaining")
    public LeagueRemainingQuizzesResponse remaining(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId) {
        return LeagueRemainingQuizzesResponse.from(remainingService.remaining(leagueId, jwt.getSubject()));
    }

    @Operation(summary = "리그 문항 채점", description = "서버가 selectedChoice 와 정답을 비교해 기록한다(한 문항은 한 번만). elapsedMs 는 앱 측정 풀이 시간 — "
            + "0 미만·누락 400, 10000 초과는 10000 으로 저장하고 오답(문항당 제한 시간 10초 — 정답 보기여도 오답). FSRS·review_log 불변. "
            + "검증 순서: elapsedMs 400 → 리그 404 → 참가자 403 → 진행 중 409 → 폴더 문항 404 → 이미 풀이 409.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "채점 결과(correct·answer) + 내 진행(solvedCount·correctCount·totalElapsedMs)"),
            @ApiResponse(responseCode = "400", description = "LEAGUE_INVALID_ELAPSED"),
            @ApiResponse(responseCode = "403", description = "LEAGUE_NOT_PARTICIPANT"),
            @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND · LEAGUE_QUIZ_NOT_IN_LEAGUE"),
            @ApiResponse(responseCode = "409", description = "LEAGUE_NOT_RUNNING · LEAGUE_QUIZ_ALREADY_ANSWERED")})
    @PostMapping("/{leagueId}/quizzes/{quizId}/answer")
    public AnswerLeagueQuizResponse answer(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId,
                                           @PathVariable String quizId, @RequestBody AnswerLeagueQuizRequest request) {
        return AnswerLeagueQuizResponse.from(
                answerService.answer(leagueId, jwt.getSubject(), quizId, request.selectedChoice(), request.elapsedMs()));
    }

    @Operation(summary = "리그 순위표", description = "조회 시 집계(실시간). 정답률 = 맞힌 수 / 전체 문제 수(안 푼 문제 = 오답). "
            + "정답률 desc → 총 풀이 시간 asc → 참가순. 종료 후 1위가 winner. 참가자가 아니어도 조회 가능(me=null).")
    @ApiResponses({@ApiResponse(responseCode = "200"), @ApiResponse(responseCode = "404", description = "LEAGUE_NOT_FOUND")})
    @GetMapping("/{leagueId}/ranking")
    public LeagueRankingResponse ranking(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId) {
        return LeagueRankingResponse.from(queryService.ranking(leagueId, jwt.getSubject()), jwt.getSubject());
    }
}
