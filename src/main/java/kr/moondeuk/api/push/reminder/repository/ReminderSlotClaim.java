package kr.moondeuk.api.push.reminder.repository;

import java.time.Instant;

/** 슬롯 발송 선점 — 인스턴스가 여러 대여도 슬롯마다 멤버당 하나만 true 를 받는다. */
public interface ReminderSlotClaim {

    boolean claim(String memberId, String kind, Instant slotStart, Instant now);
}
