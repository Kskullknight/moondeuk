package kr.moondeuk.api.push.application;

import kr.moondeuk.api.push.repository.PushScheduleStore;
import kr.moondeuk.api.review.reviewcard.repository.MemberDueReader;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;

/**
 * 유저별 다음 발사 예약 관리 (DEV-528) — 예약은 유저당 1건, 항상 "가장 이른 미래 due"를 가리킨다.
 * 실패는 삼킨다 — 예약 갱신이 채점·생성 흐름을 깨면 안 된다.
 */
@Slf4j
@Service
public class PushScheduleService implements PushRescheduler {

    private final MemberDueReader dueReader;
    private final PushScheduleStore scheduleStore;

    public PushScheduleService(MemberDueReader dueReader, PushScheduleStore scheduleStore) {
        this.dueReader = dueReader;
        this.scheduleStore = scheduleStore;
    }

    @Override
    public void reschedule(String memberId) {
        try {
            Optional<Instant> nextDue = dueReader.nextDueAfter(memberId, Instant.now());
            if (nextDue.isPresent()) {
                scheduleStore.upsert(memberId, nextDue.get());
            } else {
                scheduleStore.delete(memberId);
            }
        } catch (Exception e) {
            log.error("푸시 발사 예약 갱신 실패(다음 채점·생성에서 재시도): memberId={}", memberId, e);
        }
    }

    @Override
    public void scheduleImmediate(String memberId) {
        try {
            scheduleStore.upsert(memberId, Instant.now());
        } catch (Exception e) {
            log.error("푸시 즉시 발사 예약 실패: memberId={}", memberId, e);
        }
    }
}
