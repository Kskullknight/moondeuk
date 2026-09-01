package kr.moondeuk.api.invite.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.invite.api.dto.MyInviteResponse;
import kr.moondeuk.api.invite.api.dto.RedeemInviteRequest;
import kr.moondeuk.api.invite.api.dto.RedeemInviteResponse;
import kr.moondeuk.api.invite.application.InviteService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "친구 초대", description = "초대 코드 발급·공유 링크·귀속 처리")
@RestController
@RequestMapping("/api/invites")
@RequiredArgsConstructor
public class InviteController {

    private final InviteService inviteService;

    @Operation(summary = "내 초대 정보 조회",
            description = "초대 코드·공유 링크·초대 성공 수를 반환한다. 코드가 없으면 이 시점에 발급한다(멱등).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "초대 정보 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "인증 실패")
    })
    @GetMapping("/me")
    public MyInviteResponse getMyInvite(@AuthenticationPrincipal Jwt jwt) {
        return inviteService.getMyInvite(jwt.getSubject());
    }

    @Operation(summary = "초대 코드 귀속",
            description = "가입 후 24시간 이내의 회원이 초대 코드를 등록해 초대 관계를 기록한다. 보상 지급은 하지 않는다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "귀속 완료", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "인증 실패"),
            @ApiResponse(responseCode = "403", description = "가입 24시간 초과 (code=REDEEM_WINDOW_EXPIRED)"),
            @ApiResponse(responseCode = "404", description = "존재하지 않는 코드 (code=INVITE_CODE_NOT_FOUND)"),
            @ApiResponse(responseCode = "409", description = "자기 초대(code=SELF_INVITE) 또는 이미 귀속됨(code=ALREADY_REDEEMED)")
    })
    @PostMapping("/redeem")
    @ResponseStatus(HttpStatus.CREATED)
    public RedeemInviteResponse redeem(@AuthenticationPrincipal Jwt jwt,
                                       @RequestBody RedeemInviteRequest request) {
        inviteService.redeem(jwt.getSubject(), request.code());
        return new RedeemInviteResponse(true);
    }
}
