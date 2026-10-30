package kr.moondeuk.api.review.reviewlog.domain;

// 풀이가 일어난 곳(DEV-626). review_log.source varchar(20). 기존 행과 미전송 요청은 null.
// quiz.source_type(출처 FILE·NOTION)·GenerationSource 와 다른 개념이라 이름을 ReviewSource 로 둔다.
public enum ReviewSource {
    LOCKSCREEN,
    APP
}
