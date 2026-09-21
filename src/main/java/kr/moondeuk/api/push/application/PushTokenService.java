package kr.moondeuk.api.push.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.domain.PushPlatform;
import kr.moondeuk.api.push.domain.PushTokenKind;
import kr.moondeuk.api.push.repository.PushTokenStore;
import org.springframework.stereotype.Service;

@Service
public class PushTokenService {

    private final PushTokenStore tokenStore;
    private final PushRescheduler rescheduler;

    public PushTokenService(PushTokenStore tokenStore, PushRescheduler rescheduler) {
        this.tokenStore = tokenStore;
        this.rescheduler = rescheduler;
    }

    /** 등록 직후 예약도 갱신한다 — 첫 로그인 기기가 다음 due 발사를 바로 받도록. */
    public void register(String memberId, PushPlatform platform, PushTokenKind kind, String token) {
        tokenStore.upsert(new PushToken(token, memberId, platform, kind));
        rescheduler.reschedule(memberId);
    }

    public void unregister(String memberId, String token) {
        tokenStore.deleteOwned(memberId, token);
    }
}
