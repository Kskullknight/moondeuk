package kr.moondeuk.api.push.reminder.api.dto;

import jakarta.validation.constraints.NotNull;

public record UpdateReminderSettingRequest(@NotNull Boolean enabled) {
}
