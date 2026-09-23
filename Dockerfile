# jar는 여기서 빌드한다 (Jenkins 에이전트에는 Gradle/JDK 없음). 테스트는 CI 파이프라인 정책상 스킵.
FROM eclipse-temurin:21-jdk AS builder
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
# 소스 변경 시에도 의존성 다운로드 레이어가 캐시되도록 소스 COPY 전에 해석해 둔다
RUN ./gradlew --no-daemon dependencies --quiet > /dev/null || true
COPY src src
RUN ./gradlew --no-daemon bootJar -x test

FROM eclipse-temurin:21-jre
# 슬라이드 변환은 LibreOffice(soffice --headless)에 위임한다 — POI 자체 렌더링 대체(2026-09-23 tofu·메모리 실사례).
# fonts-noto-cjk: 원본 글꼴(Pretendard 등) 부재 시 대체할 한글 OS 폰트 — 없으면 한글이 tofu(□)로 변환된다.
RUN apt-get update && apt-get install -y --no-install-recommends \
        fontconfig libreoffice-impress fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /app/src/main/resources/fonts/ /usr/local/share/fonts/
RUN fc-cache -f
ENV JAVA_TOOL_OPTIONS="-Djava.awt.headless=true"
WORKDIR /app
COPY --from=builder /app/build/libs/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
