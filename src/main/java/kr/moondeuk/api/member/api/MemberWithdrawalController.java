package kr.moondeuk.api.member.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.member.application.MemberWithdrawalService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@Tag(name = "회원", description = "회원 탈퇴")
@RestController
@RequestMapping("/api/members/me")
@RequiredArgsConstructor
public class MemberWithdrawalController {

    private final MemberWithdrawalService memberWithdrawalService;

    @Operation(summary = "회원 탈퇴",
            description = "회원을 소프트 삭제하고 모든 refresh token을 무효화한다. 30일 유예 후 영구 삭제된다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "탈퇴 완료"),
            @ApiResponse(responseCode = "401", description = "미인증 또는 이미 탈퇴한 회원")
    })
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@AuthenticationPrincipal Jwt jwt) {
        memberWithdrawalService.withdraw(jwt.getSubject());
    }

    @Operation(summary = "회원 복구",
            description = "유예 기간중에 사용자가 복구를 요청하면 계정의 삭제 상태를 무효화 한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "복구 완료"),
            @ApiResponse(responseCode = "401", description = "미인증 회원")
    })
    @PatchMapping("/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restoreMember(@AuthenticationPrincipal Jwt jwt) {
        memberWithdrawalService.restore(jwt.getSubject());
    }
}
