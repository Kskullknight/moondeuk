package kr.moondeuk.api.push.broadcast.application;

/** 관리자 브로드캐스트 발송 명령 (DEV-619) — kind 가 reminder_log 멱등 키다. */
public record BroadcastCommand(String kind, String title, String body, String deeplinkType, boolean dryRun) {
}
