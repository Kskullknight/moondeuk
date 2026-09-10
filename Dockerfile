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
# 슬라이드 렌더링(Java2D)용 fontconfig — 글꼴은 jar에 번들(DEV-475)
RUN apt-get update && apt-get install -y --no-install-recommends fontconfig && rm -rf /var/lib/apt/lists/*
ENV JAVA_TOOL_OPTIONS="-Djava.awt.headless=true"
WORKDIR /app
COPY --from=builder /app/build/libs/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
