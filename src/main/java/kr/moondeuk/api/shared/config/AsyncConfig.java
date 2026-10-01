package kr.moondeuk.api.shared.config;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;

import java.util.Map;

@Configuration
@EnableAsync
public class AsyncConfig {

    // MDC와 함께 OTel 컨텍스트도 넘긴다 — 팬아웃 안의 LLM 스팬이 제출 스레드의 파일 스팬에 자식으로 붙어
    // Langfuse에서 파일 하나가 트레이스 하나로 묶인다 (DEV-583). OTel 컨텍스트는 Scope 종료로 원래대로 되돌린다.
    @Bean
    public TaskDecorator mdcTaskDecorator() {
        return runnable -> {
            Map<String, String> context = MDC.getCopyOfContextMap();
            Context otelContext = Context.current();
            return () -> {
                if (context != null) {
                    MDC.setContextMap(context);
                }
                try (Scope ignored = otelContext.makeCurrent()) {
                    runnable.run();
                } finally {
                    MDC.clear();
                }
            };
        };
    }

    // 블로킹 I/O 팬아웃 전용 — 청킹 실험(DEV-441/442)의 임베딩 배치·세그먼트 요약·워크벤치 파이프라인에 더해,
    // 운영 퀴즈 생성 잡의 파일별 병렬 처리(QuizGenerationService)와 클러스터·PDF 슬라이스 팬아웃도 이 실행기를 쓴다.
    // "커스텀 풀 임의 추가 금지" 원칙의 단일 예외: 크기가 있는 풀이 아니라 Java 21 가상 스레드라 튜닝·누수 대상이 없고,
    // Boot 기본 applicationTaskExecutor(코어 8)에서 팬아웃 안의 팬아웃이 join으로 서로를 기다리면 데드락이 나며
    // 운영 퀴즈 생성 잡(@Async)까지 굶기기 때문. 상세: docs/architecture/2026-08-25-virtual-thread-executor.md
    // 통합 테스트가 같은 이름으로 SyncTaskExecutor를 올린다 — 설정 클래스 처리 순서와 무관하게 테스트 빈이 이기도록 조건부
    @Bean("virtualTaskExecutor")
    @ConditionalOnMissingBean(name = "virtualTaskExecutor")
    public AsyncTaskExecutor virtualTaskExecutor(TaskDecorator mdcTaskDecorator) {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("vt-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(mdcTaskDecorator);
        return executor;
    }
}
