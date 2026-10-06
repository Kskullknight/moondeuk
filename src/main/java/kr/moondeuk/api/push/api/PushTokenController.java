package kr.moondeuk.api.push.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.moondeuk.api.push.api.dto.DeletePushTokenRequest;
import kr.moondeuk.api.push.api.dto.RegisterPushTokenRequest;
import kr.moondeuk.api.push.application.PushTokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "푸시 토큰", description = "복습 due 푸시(DEV-528)용 기기 토큰 등록·해제")
@RestController
@RequestMapping("/api/push/tokens")
@RequiredArgsConstructor
public class PushTokenController {

    private final PushTokenService pushTokenService;

    @Operation(summary = "푸시 토큰 등록",
            description = "기기 푸시 토큰을 등록한다(같은 토큰 재등록 = 갱신, 계정 전환 시 소유자 교체). "
                    + "iOS는 kind=LA_START(push-to-start Live Activity)·APNS_ALERT(리마인더 배너), AOS는 kind=FCM.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "등록 완료"),
            @ApiResponse(responseCode = "400", description = "필드 누락·잘못된 platform/kind")
    })
    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void register(@AuthenticationPrincipal Jwt jwt,
                         @Valid @RequestBody RegisterPushTokenRequest request) {
        pushTokenService.register(jwt.getSubject(), request.platform(), request.kind(), request.token());
    }

    @Operation(summary = "푸시 토큰 해제",
            description = "로그아웃 시 호출 — 본인 소유 토큰만 삭제된다. 탈퇴는 서버가 하드 삭제 배치에서 정리한다.")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "해제 완료(없던 토큰도 204)"))
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@AuthenticationPrincipal Jwt jwt,
                           @Valid @RequestBody DeletePushTokenRequest request) {
        pushTokenService.unregister(jwt.getSubject(), request.token());
    }
}
