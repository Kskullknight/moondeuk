package kr.moondeuk.api.member.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.member.api.dto.MemberSettingResponse;
import kr.moondeuk.api.member.api.dto.UpdateMemberSettingRequest;
import kr.moondeuk.api.member.application.MemberSettingService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "회원 설정", description = "잠금화면·알림 권한 등 회원 설정 조회·수정")
@RestController
@RequestMapping("/api/members/me/settings")
@RequiredArgsConstructor
public class MemberSettingController {

    private final MemberSettingService memberSettingService;

    @Operation(summary = "내 설정 조회",
            description = "회원 설정을 반환한다. 저장된 설정이 없으면 기본값(모두 false)을 반환한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "설정 반환", useReturnTypeSchema = true)
    })
    @GetMapping
    public MemberSettingResponse getSettings(@AuthenticationPrincipal Jwt jwt) {
        return memberSettingService.getSettings(jwt.getSubject());
    }

    @Operation(summary = "내 설정 수정",
            description = "회원 설정을 부분 수정한다. 포함된 필드만 변경되며, 최소 한 필드는 포함해야 한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정된 설정 반환", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "수정할 필드 없음")
    })
    @PatchMapping
    public MemberSettingResponse updateSettings(@AuthenticationPrincipal Jwt jwt,
                                                @RequestBody UpdateMemberSettingRequest request) {
        return memberSettingService.updateSettings(jwt.getSubject(), request);
    }
}
