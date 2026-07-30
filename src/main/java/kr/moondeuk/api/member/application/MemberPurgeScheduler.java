package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.domain.Member;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 매일 새벽 4시(KST) 탈퇴 유예 30일이 지난 회원을 하드 삭제한다.
 * 회원별 개별 트랜잭션(purgeMember) — 한 명 실패가 배치 전체를 멈추지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemberPurgeScheduler {

    static final Duration GRACE_PERIOD = Duration.ofDays(30);

    private final MemberPurgeService purgeService;

    @Scheduled(cron = "0 0 4 * * *", zone = "Asia/Seoul")
    public void purgeExpiredMembers() {
        Instant threshold = Instant.now().minus(GRACE_PERIOD);
        List<Member> expired = purgeService.findExpired(threshold);
        if (expired.isEmpty()) {
            return;
        }
        log.info("탈퇴 유예 만료 회원 하드 삭제 시작: {}명", expired.size());
        int failed = 0;
        for (Member member : expired) {
            try {
                purgeService.purgeMember(member.getMemberId(), threshold);
            } catch (Exception e) {
                failed++;
                log.error("회원 하드 삭제 실패, 다음 배치에서 재시도: memberId={}",
                        member.getMemberId(), e);
            }
        }
        log.info("탈퇴 유예 만료 회원 하드 삭제 완료: 성공 {}명, 실패 {}명",
                expired.size() - failed, failed);
    }
}
