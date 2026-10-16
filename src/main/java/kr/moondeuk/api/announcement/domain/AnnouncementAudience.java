package kr.moondeuk.api.announcement.domain;

/** 공지 노출 대상 (DEV-619) — PREMIUM 은 구독 활성(expires_at > now) 회원에게만 노출된다. */
public enum AnnouncementAudience {
    ALL,
    PREMIUM
}
