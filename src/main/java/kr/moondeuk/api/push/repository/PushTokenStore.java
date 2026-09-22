package kr.moondeuk.api.push.repository;

import kr.moondeuk.api.push.domain.PushToken;

import java.util.List;

public interface PushTokenStore {

    /** 토큰 PK upsert — 기기 재사용(계정 전환) 시 소유자가 교체된다. */
    void upsert(PushToken token);

    /** 본인 소유일 때만 삭제(로그아웃) — 남의 토큰 삭제 방지. */
    void deleteOwned(String memberId, String token);

    /** 탈퇴 하드 삭제용. */
    void deleteAllByMemberId(String memberId);

    List<PushToken> findAllByMemberId(String memberId);
}
