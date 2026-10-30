package kr.moondeuk.api.push.reminder.application;

import kr.moondeuk.api.push.domain.PushToken;
import kr.moondeuk.api.push.reminder.domain.ReminderMessage;
import kr.moondeuk.api.push.repository.PushTokenStore;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * 이벤트성 푸시(회독 완료·생성 완료 등)의 공용 토큰 팬아웃.
 * 토큰 단위 실패 격리 — 센더 예외는 삼키고 다른 토큰 발송을 계속한다. 센더가 false 를 돌려주면 무효 토큰으로 보고 지운다.
 */
@Slf4j
public final class ReminderFanout {

    private ReminderFanout() {
    }

    /** 토큰마다 지원·준비된 센더로 보낸다. {@code logLabel} 은 로그 접두(예: "리포트 완료 푸시"). */
    public static void sendToTokens(List<ReminderSender> senders, PushTokenStore tokenStore,
                                    List<PushToken> tokens, ReminderMessage message, String logLabel) {
        for (PushToken token : tokens) {
            for (ReminderSender sender : senders) {
                if (!sender.supports(token.kind()) || !sender.ready()) {
                    continue;
                }
                try {
                    if (sender.send(token, message)) {
                        log.info("{} 발송: memberId={} kind={}", logLabel, token.memberId(), token.kind());
                    } else {
                        tokenStore.deleteOwned(token.memberId(), token.token());
                        log.info("무효 푸시 토큰 정리: memberId={} kind={}", token.memberId(), token.kind());
                    }
                } catch (Exception e) {
                    log.error("{} 토큰 발송 실패: memberId={} kind={}", logLabel, token.memberId(), token.kind(), e);
                }
            }
        }
    }

    /** 제목에 넣을 폴더명을 {@code max} 자로 줄이고 넘으면 "…" 를 붙인다. */
    public static String shortenFolderName(String folderName, int max) {
        return folderName.length() <= max ? folderName : folderName.substring(0, max) + "…";
    }
}
