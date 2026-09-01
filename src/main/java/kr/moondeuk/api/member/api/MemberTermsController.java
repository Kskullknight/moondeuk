package kr.moondeuk.api.member.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.moondeuk.api.member.api.dto.AgreeTermsRequest;
import kr.moondeuk.api.member.api.dto.TermsStatusResponse;
import kr.moondeuk.api.member.application.MemberTermsService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "회원 약관 동의", description = "계정 단위 약관 동의 상태 조회·동의 처리")
@RestController
@RequestMapping("/api/members/me/terms")
@RequiredArgsConstructor
public class MemberTermsController {

    private final MemberTermsService memberTermsService;

    @Operation(summary = "내 약관 동의 상태 조회",
            description = "현재 버전 약관에 대한 계정 단위 동의 여부를 반환한다. 재로그인하지 않는 장수 세션도 약관 개정을 알 수 있도록 앱 시작 시 호출을 권장한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "약관 동의 상태 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "401", description = "인증 실패"),
            @ApiResponse(responseCode = "404", description = "회원 없음")
    })
    @GetMapping
    public TermsStatusResponse getTerms(@AuthenticationPrincipal Jwt jwt) {
        return TermsStatusResponse.from(memberTermsService.getTerms(jwt.getSubject()));
    }

    @Operation(summary = "약관 동의 처리",
            description = "사용자가 본 약관 버전으로 동의를 기록한다. 서버 현재 버전과 다르면 409(TERMS_VERSION_MISMATCH)와 현재 버전을 반환한다. "
                    + "같은 버전 재요청은 멱등하며 최초 동의 시각을 보존한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "동의 상태 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "termsVersion 누락"),
            @ApiResponse(responseCode = "401", description = "인증 실패"),
            @ApiResponse(responseCode = "404", description = "회원 없음"),
            @ApiResponse(responseCode = "409", description = "약관 버전 불일치")
    })
    @PostMapping("/agree")
    public TermsStatusResponse agree(@AuthenticationPrincipal Jwt jwt,
                                     @Valid @RequestBody AgreeTermsRequest request) {
        return TermsStatusResponse.from(memberTermsService.agreeToTerms(jwt.getSubject(), request.termsVersion()));
    }
}
