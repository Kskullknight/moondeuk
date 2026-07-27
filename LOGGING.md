# 로그 규약 (DEV-300)

## 필드

stdout JSON Lines (dev 프로파일만 텍스트). 필드: `@timestamp`, `level`, `logger_name`, `message`,
`traceId`, `spanId`, `userId`(인증 시), `stack_trace`(예외 시).

## 조회

로컬: `docker/README.md`의 모니터링 스택 절 참조. 운영: Phase B(모니터링 호스트) 구축 후 Grafana.
요청 하나 추적: 응답 헤더 `X-Trace-Id` 값으로 `{...} | json | traceId="..."`.

## 작성 규칙 (코드 리뷰 체크 항목)

1. **원문 금지** — 학습 자료 본문·퀴즈 문항·노션 페이지 내용을 로그에 넣지 않는다. ID·길이·개수만.
2. 토큰·시크릿은 인코더가 마스킹하지만(Bearer/secret_/ntn_), 마스킹을 믿고 넣지 않는다 — 애초에 안 찍는 게 원칙.
3. 예외는 메시지 요약이 아니라 예외 객체를 로거 마지막 인자로 넘긴다 (`log.error("...", e)`) — stack_trace 필드로 나가야 추적 가능.
4. 반복 루프 안에서 INFO 금지 (건당 로그는 DEBUG).
