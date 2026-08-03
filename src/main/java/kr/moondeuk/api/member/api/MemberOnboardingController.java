package kr.moondeuk.api.member.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.member.api.dto.OnboardingStatusResponse;
import kr.moondeuk.api.member.application.MemberOnboardingService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "회원 온보딩", description = "계정 단위 온보딩 완료 여부 조회·완료 처리")
@RestController
@RequestMapping("/api/members/me/onboarding")
@RequiredArgsConstructor
public class MemberOnboardingController {

    private final MemberOnboardingService memberOnboardingService;

    @Operation(summary = "내 온보딩 상태 조회",
            description = "계정 단위 온보딩 완료 여부를 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "온보딩 상태 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "인증 실패"),
            @ApiResponse(responseCode = "404", description = "회원 없음")
    })
    @GetMapping
    public OnboardingStatusResponse getOnboarding(@AuthenticationPrincipal Jwt jwt) {
        return new OnboardingStatusResponse(memberOnboardingService.getOnboarding(jwt.getSubject()));
    }

    @Operation(summary = "온보딩 완료 처리",
            description = "계정의 온보딩을 완료 상태로 전환한다. 일방향 전이이며, 이미 완료된 계정이 다시 호출해도 같은 응답을 반환한다(멱등).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "완료 상태 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "인증 실패"),
            @ApiResponse(responseCode = "404", description = "회원 없음")
    })
    @PostMapping("/complete")
    public OnboardingStatusResponse complete(@AuthenticationPrincipal Jwt jwt) {
        return new OnboardingStatusResponse(memberOnboardingService.completeOnboarding(jwt.getSubject()));
    }
}
