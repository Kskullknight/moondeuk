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
# 오피스(ppt·pptx·doc·docx) 변환은 LibreOffice(soffice --headless)에 위임한다 — POI 자체 렌더링 대체(2026-09-23 tofu·메모리 실사례).
# fonts-noto-cjk: 원본 글꼴(Pretendard 등) 부재 시 대체할 한글 OS 폰트 — 없으면 한글이 tofu(□)로 변환된다.
# libopenjp2-tools: opj_decompress — 회전 판정 이미지용 JPEG 2000 스캔을 낮은 해상도 단계만 디코드(JpxPageImageSource)
RUN apt-get update && apt-get install -y --no-install-recommends \
        fontconfig libreoffice-impress libreoffice-writer fonts-noto-cjk libopenjp2-tools \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /app/src/main/resources/fonts/ /usr/local/share/fonts/
RUN fc-cache -f
# 힙 = 컨테이너 램의 40% (2GB 태스크 기준 ~820MB). 디폴트 25%(512MB)에서는 minor GC가 4초에 1번·
# humongous 할당 GC 1,689회/일로 과빈발했다. 50%로 안 올린 이유: soffice(LibreOffice) 변환 프로세스가
# 같은 컨테이너 램을 피크 수백 MB 쓴다 — 힙+비힙(~440MB)+soffice 합이 2GB를 넘으면 태스크가 OOMKill 된다.
# G1HeapRegionSize=8m: 문서 버퍼(수 MB byte[])가 humongous(리전 절반 초과) 판정을 피하도록 리전 확대.
ENV JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -XX:MaxRAMPercentage=40.0 -XX:InitialRAMPercentage=40.0 -XX:G1HeapRegionSize=8m"
WORKDIR /app
COPY --from=builder /app/build/libs/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
