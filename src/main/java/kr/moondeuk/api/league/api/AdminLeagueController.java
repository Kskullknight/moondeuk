package kr.moondeuk.api.league.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import kr.moondeuk.api.credit.application.AdminAccessDeniedException;
import kr.moondeuk.api.credit.application.AdminGuard;
import kr.moondeuk.api.league.api.dto.AdminLeagueResponse;
import kr.moondeuk.api.league.api.dto.CreateLeagueRequest;
import kr.moondeuk.api.league.api.dto.CreateLeagueResponse;
import kr.moondeuk.api.league.application.LeagueAdminService;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "관리자 리그", description = "운영진 리그 개설·목록·삭제(내부 전용, allowlist 인가)")
@RestController
@RequestMapping("/api/admin/leagues")
@RequiredArgsConstructor
public class AdminLeagueController {
    private final AdminGuard adminGuard;
    private final LeagueAdminService adminService;
    private final LeagueParticipantRepository participantRepository;
    private final Clock clock;

    @Operation(summary = "리그 개설", description = "운영 계정 폴더로 리그를 만든다. 폴더 활성 문항 수 < 10 이면 400 LEAGUE_FOLDER_TOO_SMALL. 시작일은 내일부터.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreateLeagueResponse create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateLeagueRequest request) {
        adminGuard.requireAdmin(jwt.getSubject());
        League league = adminService.create(jwt.getSubject(), request.title(), request.folderId(),
                request.startDate(), request.endDate());
        return new CreateLeagueResponse(league.getId());
    }

    @Operation(summary = "리그 목록(종료 포함, 최신순)")
    @GetMapping
    public AdminLeagueResponse list(@AuthenticationPrincipal Jwt jwt) {
        adminGuard.requireAdmin(jwt.getSubject());
        Instant now = clock.instant();
        List<AdminLeagueResponse.Item> items = adminService.list().stream()
                .map(l -> new AdminLeagueResponse.Item(l.getId(), l.getTitle(), l.getFolderId(), l.statusAt(now),
                        l.getStartsAt(), l.getEndsAt(), participantRepository.count(l.getId())))
                .toList();
        return new AdminLeagueResponse(items);
    }

    @Operation(summary = "리그 삭제", description = "시작 전(UPCOMING) 리그만. 시작 후는 409 LEAGUE_ALREADY_STARTED.")
    @DeleteMapping("/{leagueId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable String leagueId) {
        adminGuard.requireAdmin(jwt.getSubject());
        adminService.delete(leagueId);
    }

    @ResponseStatus(HttpStatus.FORBIDDEN)
    @ExceptionHandler(AdminAccessDeniedException.class)
    public void handleForbidden() {
    }
}
