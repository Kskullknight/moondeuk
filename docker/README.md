# Docker 실행 가이드

Spring Boot 4.1 / Java 21 앱을 Docker 로 실행한다. 두 가지 구성을 제공한다.

| 파일 | 구성 | 용도 |
|------|------|------|
| `docker-compose.yml` | **app + MySQL 번들** | 로컬에서 원스톱 실행. MySQL 스키마 자동 적용 |
| `docker-compose.app-only.yml` | **앱 컨테이너만** | 외부 DB(호스트 MySQL / RDS)에 연결 |

S3 / Bedrock 은 두 구성 모두 **실 AWS**를 사용한다(컨테이너로 띄우지 않음). dev 는 `S3_BUCKET` 으로 운영과 다른 버킷을 가리킨다.

---

## 1. 사전 준비 — `docker/.env`

`.env.example` 을 복사해 실제 값을 채운다. (`docker/.env` 는 커밋 금지.)

```bash
cp docker/.env.example docker/.env
```

채워야 할 실값: `MYSQL_*` 비밀번호, 실 `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY`, dev `S3_BUCKET`,
`NOTION_*`, `GOOGLE_WEB_CLIENT_ID`(콤마 구분 aud 목록), 그리고 아래에서 생성하는 JWT 키.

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

- MySQL 이 **최초 기동 시에만** `../src/main/resources/db/migration/V1__init_schema.sql` 을 실행해 테이블 8개를 만든다.
- 앱은 `db` 호스트로 datasource 가 자동 주입된다(.env 의 `SPRING_DATASOURCE_*` 불필요).

정리:

```bash
docker compose down      # 컨테이너만 정리 (DB 데이터 유지)
docker compose down -v   # DB 볼륨까지 삭제 → 다음 기동에 initdb(스키마) 재실행
```

---

## 3. 앱만 실행 (외부 DB)

외부 MySQL 에 스키마를 미리 적용한 뒤:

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
# 스키마 확인 (번들)
docker compose exec db mysql -umoondeuk -p moondeuk -e "SHOW TABLES;"   # 테이블 8개

# 앱 응답 (토큰 없이 보호 경로 → 401 이면 정상)
curl -i http://localhost:8080/api/reviews

# dev 프로파일이면 Swagger
open http://localhost:8080/swagger-ui.html
```

---

## 5. 나중에 Flyway 로 전환 (3단계)

지금 스키마 파일은 이미 Flyway 규칙(`src/main/resources/db/migration/V1__init_schema.sql`)에 맞춰 배치돼 있어, 전환 시 파일을 옮기거나 고칠 필요가 없다.

1. `build.gradle` 에 의존성 추가 (Spring Boot 4 가 자동 구성·기동 시 실행):
   ```gradle
   implementation 'org.flywaydb:flyway-core'
   runtimeOnly   'org.flywaydb:flyway-mysql'
   ```
2. `docker-compose.yml` 에서 initdb 마운트(`/docker-entrypoint-initdb.d/...`) 줄을 제거한다.
   그리고 `docker compose down -v` 로 DB 볼륨을 재생성해 빈 상태에서 Flyway 가 스키마를 만들게 한다.
   (기존 데이터를 유지해야 하면 `spring.flyway.baseline-on-migrate=true` 사용.)
3. `V1__init_schema.sql` 은 그대로 자동 인식된다. 이후 스키마 변경은 `V2__...`, `V3__...` 로 추가한다.
   (권장) `spring.jpa.hibernate.ddl-auto=validate` 로 JPA 가 Flyway 스키마와 일치하는지 검증.
