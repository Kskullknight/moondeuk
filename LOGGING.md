# 로그 규약 (DEV-300)

## 필드

stdout JSON Lines (dev 프로파일만 텍스트). 필드: `@timestamp`, `level`, `logger_name`, `message`,
`traceId`, `spanId`, `userId`(인증 시), `stack_trace`(예외 시).

## 조회

로컬: `docker/README.md`의 모니터링 스택 절 참조. 운영·dev: 파이의 Grafana — Tailscale 연결 후 `http://grafana.moondeuk.kr:3000`, Loki 에서 `{job="moondeuk-api", env="prod"}`(dev 는 `env="dev"`). 구성은 moondeuk-infra `ops/pi-monitoring`.
요청 하나 추적: 응답 헤더 `X-Trace-Id` 값으로 `{...} | json | traceId="..."`.

## 작성 규칙 (코드 리뷰 체크 항목)

1. **원문 금지** — 학습 자료 본문·퀴즈 문항·노션 페이지 내용을 로그에 넣지 않는다. ID·길이·개수만.
2. 토큰·시크릿은 인코더가 마스킹하지만(Bearer/secret_/ntn_), 마스킹을 믿고 넣지 않는다 — 애초에 안 찍는 게 원칙.
3. 예외는 메시지 요약이 아니라 예외 객체를 로거 마지막 인자로 넘긴다 (`log.error("...", e)`) — stack_trace 필드로 나가야 추적 가능.
4. 반복 루프 안에서 INFO 금지 (건당 로그는 DEBUG).

## 힙 히스토그램 이벤트 (운영 상주 힙 누수 추적)

`HEAP_HISTOGRAM_ENABLED=true` 면 `HeapHistogramScheduler` 가 `HEAP_HISTOGRAM_INTERVAL`(기본 1시간)마다
jcmd `GC.class_histogram` 과 같은 출력을 WARN **한 이벤트**로 남긴다(기본 끔 — 실행마다 Full GC 로 1초 안팎 정지).
메시지 형식: 첫 줄 `힙 히스토그램 [oldGenAfterGcMB=<GC 직후 Old Gen MB>, elapsedMs=<소요>, topLines=<N>]`,
이어서 히스토그램 헤더 2줄 + 상위 N줄(`순번: 인스턴스수 바이트 클래스명`), 마지막에 `GC.heap_info` 요약.
클래스 이름·수·바이트만 담겨 규칙 1(원문 금지)에 저촉되지 않는다.

읽는 법 — Grafana Explore 의 Loki(CloudWatch Logs 는 2026-11 계정 이전 뒤로 쓰지 않는다):

```
{job="moondeuk-api", env="prod"} | level="WARN" |= "힙 히스토그램"
```

시간대별 이벤트를 나란히 놓고 `#bytes` 가 단조 증가하는 클래스를 찾는다. `[B`·`String` 만 늘면 함께 느는
동반 클래스(예: OTel SpanData, JDK Http2Stream, 우리 패키지)로 보유자를 추정한다. `oldGenAfterGcMB` 는
Grafana `jvm_gc_live_data_size` 와 같은 값이어야 한다.
