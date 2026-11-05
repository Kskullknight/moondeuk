package kr.moondeuk.api.league.exception;

import lombok.Getter;

// 400 LEAGUE_FOLDER_TOO_SMALL — 개설 시 폴더 활성 문항 수 < League.MIN_QUIZ_COUNT. required·actual 을 응답에 싣는다.
@Getter
public class LeagueFolderTooSmallException extends RuntimeException {
    private final int required;
    private final int actual;

    public LeagueFolderTooSmallException(int required, int actual) {
        super("리그 폴더 문항이 부족합니다: 최소 " + required + ", 현재 " + actual);
        this.required = required;
        this.actual = actual;
    }
}
