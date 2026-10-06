package kr.moondeuk.api.push.reminder.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.moondeuk.api.push.reminder.api.dto.ReminderSettingResponse;
import kr.moondeuk.api.push.reminder.api.dto.UpdateReminderSettingRequest;
import kr.moondeuk.api.push.reminder.repository.ReminderStore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "리마인더 설정", description = "리마인더 푸시(DEV-592) 수신 on/off — 기본 ON")
@RestController
@RequestMapping("/api/push/reminder-setting")
@RequiredArgsConstructor
public class ReminderSettingController {

    private final ReminderStore reminderStore;

    @Operation(summary = "리마인더 수신 설정 조회")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "조회 성공"))
    @GetMapping
    public ReminderSettingResponse get(@AuthenticationPrincipal Jwt jwt) {
        return new ReminderSettingResponse(reminderStore.reminderEnabled(jwt.getSubject()));
    }

    @Operation(summary = "리마인더 수신 설정 변경")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "변경 완료"),
            @ApiResponse(responseCode = "400", description = "필드 누락")
    })
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@AuthenticationPrincipal Jwt jwt,
                       @Valid @RequestBody UpdateReminderSettingRequest request) {
        reminderStore.setReminderEnabled(jwt.getSubject(), request.enabled());
    }
}
