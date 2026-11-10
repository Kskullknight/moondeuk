package kr.moondeuk.api.support;

import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3FileDeleter;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.infrastructure.notion.RemoteImageDownloader;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.AsyncConfigurer;

import java.util.concurrent.Executor;

/**
 * 모든 API 통합 테스트가 공유하는 페이크 빈 모음.
 *
 * <p>클래스별 TestConfiguration을 두면 컨텍스트 캐시 키가 갈라져 클래스 수만큼
 * 컨텍스트가 부팅되므로, 외부 의존(AWS S3·Bedrock)과 비동기 실행을 여기서 한 번에 대체한다.
 */
@TestConfiguration
public class ApiTestConfig {

    // 비동기 작업(노션 수집·퀴즈 생성)을 요청 스레드에서 실행해 테스트를 결정적으로 만든다
    // (applicationTaskExecutor 빈 교체만으로는 @Async에 적용되지 않아 AsyncConfigurer로 강제한다)
    @Bean
    public AsyncConfigurer syncAsyncConfigurer() {
        return new AsyncConfigurer() {
            @Override
            public Executor getAsyncExecutor() {
                return new SyncTaskExecutor();
            }
        };
    }

    // 청킹 실험 팬아웃(임베딩 배치·세그먼트 요약·워크벤치 파이프라인)을 요청 스레드에서 실행한다 —
    // @Async가 아니라 직접 제출이라 AsyncConfigurer가 안 먹으므로 빈 이름으로 덮어쓴다 (allow-bean-definition-overriding=true)
    @Bean("virtualTaskExecutor")
    public TaskExecutor syncVirtualTaskExecutor() {
        return new SyncTaskExecutor();
    }

    // 워크벤치 비용 조회 — 실 LangSmith 호출 금지. 파이프라인 baseline 호출 1건(가격 있음)·semantic 호출 1건(가격 없음)을 돌려준다
    @Bean
    @Primary
    public kr.moondeuk.api.review.workbench.application.WorkbenchCostSource fakeWorkbenchCostSource() {
        return runId -> java.util.List.of(
                new kr.moondeuk.api.review.workbench.domain.TracedLlmCall("baseline", "test.generation-model", 1000, 100, 0.0123),
                new kr.moondeuk.api.review.workbench.domain.TracedLlmCall("semantic", "unpriced-model", 500, 50, null));
    }

    // 무료 체험 저장소 — 운영 구현에 위임하되 재생성 교체 트랜잭션 실패를 한 번 주입할 수 있다(DEV-634)
    @Bean
    @Primary
    public FailableReportFreeTrialRepository failableReportFreeTrialRepository(
            kr.moondeuk.api.review.report.repository.ReportFreeTrialRepositoryImpl delegate) {
        return new FailableReportFreeTrialRepository(delegate);
    }

    // 생성 큐 경로(DEV-694) — 기본 꺼짐. 큐 경로 종단 테스트가 켜고 끈다(컨텍스트를 새로 띄우지 않게)
    @Bean
    @Primary
    public ToggleableQueueLaunchPolicy toggleableQueueLaunchPolicy(
            kr.moondeuk.api.review.generation.application.GenerationRouter router) {
        return new ToggleableQueueLaunchPolicy(router);
    }

    // 운영 빈 이름을 그대로 덮어쓴다 — allow-bean-definition-overriding=true 필요
    @Bean("sdkBedrockLlmClient")
    public LlmClient sdkBedrockLlmClient() {
        return new FakeLlmClient();
    }

    // 회전 판정(워크벤치) — 실 OpenAI Decisions 호출 금지. 운영 빈(OpenAiDecisionClient)보다 우선한다
    @Bean
    @Primary
    public FakeDecisionClient fakeDecisionClient() {
        return new FakeDecisionClient();
    }

    // 적층 실험(DEV-415)의 경계 판정용 임베딩 — 실 Titan 호출 금지, 항상 같은 벡터를 반환해
    // 유사도 1(경계 없음)로 고정한다. 경계 시나리오는 서비스 단위 테스트에서 목으로 다룬다.
    @Bean
    @Primary
    public kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient fakeEmbeddingClient() {
        return text -> new float[]{1f, 0f};
    }

    // 운영 빈(PrivateS3ContentReader)의 실 S3 호출을 막는다 — URL별 등록 바이트 반환.
    // 같은 이름 @Bean은 main @Configuration이 이겨 덮어쓸 수 없으므로 @Primary로 우선시킨다
    // (운영에선 primary가 없어 주입 지점의 파라미터 이름 s3ContentReader로 BedrockConfig 빈이 선택된다).
    @Bean
    @Primary
    public FakeS3ContentReader fakeS3ContentReader(FakeS3ContentWriter fakeS3ContentWriter) {
        return new FakeS3ContentReader(fakeS3ContentWriter);
    }

    @Bean
    @Primary
    public FakeS3ContentWriter fakeS3ContentWriter() {
        return new FakeS3ContentWriter();
    }

    // 퀴즈 가져가기(리그 v3)의 원본 파일 복사 — 실 CopyObject 대신 기록
    @Bean
    @Primary
    public FakeS3ObjectCopier fakeS3ObjectCopier(FakeS3ContentWriter fakeS3ContentWriter) {
        return new FakeS3ObjectCopier(fakeS3ContentWriter);
    }

    // 업로드 완료 시점의 원본 읽기(슬라이드 렌더링) — 키별 등록 바이트 반환
    @Bean
    @Primary
    public FakeS3ObjectReader fakeS3ObjectReader() {
        return new FakeS3ObjectReader();
    }

    // PAGE_PDF 파생물 저장(S3PdfSliceStore)의 실 S3 호출을 막는다 — 키 규칙 동일, 바이트 보관
    @Bean
    @Primary
    public FakePdfSliceStore fakePdfSliceStore() {
        return new FakePdfSliceStore();
    }

    // PDF 텍스트 변환 결과 캐시(S3PdfTranscriptStore)의 실 S3 호출을 막는다 — 키 규칙 동일, 메모리 보관
    @Bean
    @Primary
    public FakePdfTranscriptStore fakePdfTranscriptStore() {
        return new FakePdfTranscriptStore();
    }

    @Bean
    @Primary
    public S3UploadUrlIssuer fakeS3UploadUrlIssuer() {
        return new FakeS3UploadUrlIssuer();
    }

    // S3FileDeleter는 @Bean 팩토리 생성 — 테스트에서 실제 AWS 호출 없이 no-op으로 교체
    @Bean
    @Primary
    public S3FileDeleter fakeS3FileDeleter() {
        return new S3FileDeleter(null, "test-bucket") {
            @Override
            public void deleteQuietly(String url) {
                // no-op in tests
            }
        };
    }

    // 실 HTTP 다운로드 금지 — 노션 이미지 이관은 URL별로 등록된 페이크 응답을 쓴다
    @Bean
    @Primary
    public RemoteImageDownloader fakeRemoteImageDownloader() {
        return new FakeRemoteImageDownloader();
    }

    // 브로드캐스트 푸시(DEV-619) — 실 FCM/APNS 호출 없이 발송을 기록한다
    // (운영 센더는 키 미설정으로 ready=false, 이 빈이 유일한 ready 센더가 된다.
    //  기존 리마인더 cron은 test application.properties에서 "-"로 꺼 둔다)
    @Bean
    public RecordingReminderSender recordingReminderSender() {
        return new RecordingReminderSender();
    }

    // 브로드캐스트 푸시(DEV-619) — reminder_sent 계측 발행을 기록한다
    // (PostHog 클라이언트 부재 시 운영 빈은 no-op이라 관찰 불가 — @Primary로 대체)
    @Bean
    @Primary
    public RecordingPostHogAnalytics recordingPostHogAnalytics() {
        return new RecordingPostHogAnalytics();
    }
}
