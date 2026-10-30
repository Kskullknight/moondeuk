# syntax=docker/dockerfile:1

# ---- build stage: Gradle 로 bootJar 빌드 (JDK 21) ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# 빌드 컨텍스트는 리포 루트 (compose 의 context: ..)
# 래퍼/의존성 파일 먼저 복사해 레이어 캐시 활용
COPY gradlew settings.gradle build.gradle ./
COPY gradle ./gradle
RUN chmod +x gradlew && ./gradlew --version --no-daemon

COPY src ./src
# 테스트는 H2 등 별도 환경이 필요하므로 이미지 빌드에서는 스킵
RUN ./gradlew bootJar -x test --no-daemon

# ---- run stage: JRE 21 런타임 ----
FROM eclipse-temurin:21-jre AS runtime
# 오피스 변환은 LibreOffice(soffice --headless) — 운영 이미지(Dockerfile.runtime)와 같은 패키지로 로컬에서도 ppt·docx 를 변환한다.
# fonts-noto-cjk 가 없으면 한글이 tofu(□)로 변환된다. 비루트 전환 전에 설치한다.
RUN apt-get update && apt-get install -y --no-install-recommends \
        fontconfig libreoffice-impress libreoffice-writer fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*
# 운영 이미지(Dockerfile.runtime)와 JVM 옵션 동일하게 유지 — 로컬에서도 같은 GC 특성으로 재현되도록.
ENV JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -XX:MaxRAMPercentage=40.0 -XX:InitialRAMPercentage=40.0 -XX:G1HeapRegionSize=8m"
WORKDIR /app

# 비루트 유저
RUN useradd --system --create-home --uid 10001 appuser
USER appuser

# 실행 가능한 fat jar 만 복사 (-plain.jar 제외)
COPY --from=build /workspace/build/libs/api-0.0.1-SNAPSHOT.jar /app/app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
