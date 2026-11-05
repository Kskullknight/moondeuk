package kr.moondeuk.api.review.generation.infrastructure.S3;

import java.util.Optional;

// LLM 벤더가 우리 S3 문서를 직접 내려받게 하는 GET 서명 URL (2026-11-05 생성 지연 후속).
// 문서 바이트를 base64 로 요청에 실으면 조각 하나가 원본·base64·요청 JSON 으로 힙에 4~5배 올라, LLM 동시 호출만큼 쌓인다.
// 서명 URL 을 넘기면 힙에는 URL 문자열만 남는다.
public interface S3DocumentUrlSigner {

    // 꺼져 있거나 S3 객체 URL 이 아니면 빈 값 — 호출측은 기존처럼 바이트를 내려받아 싣는다
    Optional<String> presignGet(String s3Url);
}
