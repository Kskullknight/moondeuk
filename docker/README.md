# Docker 실행 가이드

Spring Boot 4.1 / Java 21 앱을 Docker 로 실행한다. 두 가지 구성을 제공한다.

| 파일 | 구성 | 용도 |
|------|------|------|
| `docker-compose.yml` | **app + MySQL 번들** | 로컬에서 원스톱 실행. MySQL 스키마 자동 적용 |
| `docker-compose.app-only.yml` | **앱 컨테이너만** | 외부 DB(호스트 MySQL / RDS)에 연결 |
| `docker-compose.queue.yml` | **로컬 SQS(ElasticMQ) + UI** | 생성 큐 경로를 실제 SQS 러너로 확인 (§5-1) |

S3 / Bedrock 은 두 구성 모두 **실 AWS**를 사용한다(컨테이너로 띄우지 않음). dev 는 `S3_BUCKET` 으로 운영과 다른 버킷을 가리킨다.

---

## 1. 사전 준비 — `docker/.env`

`.env.example` 을 복사해 실제 값을 채운다. (`docker/.env` 는 커밋 금지.)

```bash
cp docker/.env.example docker/.env
```

채워야 할 실값: `MYSQL_*` 비밀번호, 실 `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY`, dev `S3_BUCKET`,
`NOTION_*`, `GOOGLE_WEB_CLIENT_ID`(콤마 구분 aud 목록), 그리고 아래에서 생성하는 JWT 키.

`NOTION_STATE_SECRET`(노션 OAuth state 서명키)은 값이 없으면 **앱이 기동을 거부한다**.
환경마다 다른 임의 값을 쓴다:

```bash
echo "NOTION_STATE_SECRET=$(openssl rand -base64 32)"
```

### JWT 키 생성 (RSA 2048)

앱은 `app.auth.jwt.private-key`/`public-key` 를 **PEM 또는 base64(DER)** 로 받는다.
(private = PKCS#8, public = X.509 SPKI. `SecurityConfig.decodePem` 이 헤더/공백을 제거하고 base64 디코딩한다.)
env 한 줄로 넣기 편한 단일 라인 base64 DER 로 만든다:

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out /tmp/jwt_private.pem
openssl pkey -in /tmp/jwt_private.pem -pubout -out /tmp/jwt_public.pem

echo "AUTH_JWT_PRIVATE_KEY=$(openssl pkcs8 -topk8 -nocrypt -in /tmp/jwt_private.pem -outform DER | base64 | tr -d '\n')"
echo "AUTH_JWT_PUBLIC_KEY=$(openssl pkey -pubin -in /tmp/jwt_public.pem -outform DER | base64 | tr -d '\n')"
```

출력 두 줄을 `docker/.env` 에 붙여넣는다. (`macOS` 의 `base64` 는 `-w0` 대신 `tr -d '\n'` 로 개행 제거.)

---

## 2. 번들 실행 (app + MySQL)

```bash
cd docker
docker compose up --build
```

- 스키마는 앱 부팅 시 **Flyway** 가 `src/main/resources/db/migration/` 의 마이그레이션으로 적용한다.
- 앱은 `db` 호스트로 datasource 가 자동 주입된다(.env 의 `SPRING_DATASOURCE_*` 불필요).
- 과거 initdb 방식으로 만든 볼륨이 남아 있으면 Flyway 가 "이력 없는 비어있지 않은 스키마"로 보고 기동을 거부한다 → `docker compose down -v` 후 재기동.

정리:

```bash
docker compose down      # 컨테이너만 정리 (DB 데이터 유지)
docker compose down -v   # DB 볼륨까지 삭제 → 다음 기동에 Flyway 재적용
```

---

## 3. 앱만 실행 (외부 DB)

외부 MySQL 에 빈 스키마(데이터베이스)만 만들어 두면 부팅 시 Flyway 가 테이블을 적용한다:

```bash
cd docker
docker compose -f docker-compose.app-only.yml up --build
```

`docker/.env` 의 `SPRING_DATASOURCE_URL` 로 대상 DB 를 지정한다.
- 호스트 로컬 MySQL: `jdbc:mysql://host.docker.internal:3306/moondeuk`
- 원격/RDS: `jdbc:mysql://<host>:3306/moondeuk`

---

## 4. 동작 확인

```bash
# 스키마 확인 (번들) — 도메인 테이블 11개 + flyway_schema_history
docker compose exec db mysql -umoondeuk -p moondeuk -e "SHOW TABLES;"

# 앱 응답 (토큰 없이 보호 경로 → 401 이면 정상)
curl -i http://localhost:8080/api/reviews

# dev 프로파일이면 Swagger
open http://localhost:8080/swagger-ui.html
```

---

## 5. 로그 수집 스택 (Loki · Alloy · Grafana) — DEV-300

앱과 별개로 기동하는 로컬 전용 수집 스택이다.

### 기동

```bash
cd docker
docker compose up --build -d                          # 앱 + DB 번들 (기존)
docker compose -f docker-compose.monitoring.yml up -d # 수집 스택
```

Grafana: **http://localhost:3000** (익명 Admin, 로컬 전용)
Loki: http://localhost:3100

### 동작 확인

```bash
# 앱 헬스체크 — 로그 발생 + X-Trace-Id 헤더 확인
curl -s -i localhost:8080/actuator/health

# Loki 준비 확인
curl -s localhost:3100/ready

# Grafana 준비 확인
curl -s localhost:3000/api/health
```

### LogQL 예시

Grafana → Explore → Loki 데이터소스에서 아래 쿼리를 사용한다.

```logql
# 특정 트레이스 추적 (X-Trace-Id 헤더 값을 <traceId>에 입력)
{container=~"docker-app.*"} | json | traceId="<traceId>"

# 에러 로그만
{container=~"docker-app.*"} | json | level="ERROR"

# 특정 유저 로그
{container=~"docker-app.*"} | json | userId="<id>"
```

### 정리

```bash
docker compose -f docker-compose.monitoring.yml down
docker compose down
```

---

## 5-1. 로컬 SQS 에뮬레이터 (ElasticMQ) — DEV-695

생성 큐 경로(DEV-694, SQS 6단계 워커)를 운영과 같은 SQS 러너로 돌려 본다. 폴링, 가시성 연장(하트비트), 수신 횟수,
3회 실패 뒤 DLQ 이동, 큐 깊이 지표(`task_queue_depth`)까지 같은 코드 경로를 탄다. 아무것도 설정하지 않으면 앱은
인메모리 큐(발행 즉시 자동 처리)로 돌고, 이 스택은 필요 없다.

```bash
cd docker
docker compose -f docker-compose.queue.yml up -d     # 큐 12개(본 큐 6 + DLQ 6)를 elasticmq/elasticmq.conf 로 자동 생성
open http://localhost:9325                            # UI — 큐별 메시지 수·DLQ·메시지 보내기
docker compose -f docker-compose.queue.yml down       # 메시지는 메모리에만 있다 — 내리면 사라진다
```

앱 환경변수는 `.env.example` 의 "생성 큐" 블록을 주석 해제해서 쓴다.
- `QUEUE_TRANSPORT=sqs`, `SQS_ENDPOINT_OVERRIDE`, 큐 URL 7개(본 큐 6 + transcribe-window DLQ)
- `GENERATION_QUEUE_ENABLED=true`
- `GENERATION_PIPELINE=staged`: 큐 경로는 staged 일 때만 탄다

- 앱을 호스트(IDE·`./gradlew bootRun`)에서 띄우면 `localhost:9324`, `docker-compose.yml` 의 앱 컨테이너면
  `host.docker.internal:9324` 를 가리킨다(별도 compose 라 네트워크가 다르다).
- 큐 이름 규칙은 운영과 같다: `<prefix>-gen-<논리 이름>`, DLQ 는 `<큐 이름>-dlq`. 앱의 깊이 측정기가 이 규칙으로 DLQ 를 찾는다.
  가시성·maxReceiveCount(3)는 `application.properties` 와 인프라 `modules/queues` 에 맞춰 두었다. 바꾸면 세 곳을 같이 바꾼다.
- AWS 자격증명은 실값(S3·Bedrock 용)을 그대로 둔다. ElasticMQ 는 서명을 검사하지 않는다.
- 큐에 쌓인 메시지는 남았는데 DB 를 비우면, 워커가 행이 없다고 경고하고 메시지를 버린다(정상). 깨끗이 시작하려면 스택을 내렸다 올린다.

## 6. Flyway 운영 규칙

Flyway 전환 완료(DEV-235). 부팅 시 자동 실행되며 `spring.jpa.hibernate.ddl-auto=validate` 로 엔티티-스키마 일치를 검증한다.

- 스키마 변경은 항상 새 파일로 추가: `V3__...`, `V4__...` (`src/main/resources/db/migration/`)
- 이미 적용된 마이그레이션 파일은 수정 금지 (체크섬 불일치로 기동 실패)
- ddl-auto 를 `update` 로 되돌리지 않는다
- 기존에 ddl-auto/initdb 로 만들어진 DB(예: dev 서버)는 초기화 후 배포하거나,
  데이터 유지가 필요하면 `spring.flyway.baseline-on-migrate=true` + `spring.flyway.baseline-version=2` 로 기존 스키마를 V2 로 간주시킨다.
