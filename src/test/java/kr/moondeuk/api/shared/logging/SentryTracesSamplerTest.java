package kr.moondeuk.api.shared.logging;

import io.sentry.CustomSamplingContext;
import io.sentry.SamplingContext;
import io.sentry.TransactionContext;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 센트리 트랜잭션(성능 추적) 샘플링 정책.
 * 반환값 의미 — null: 기본 sentry.traces-sample-rate에 맡김 / 0.0: 이 요청은 절대 기록하지 않음.
 */
class SentryTracesSamplerTest {

    private final SentryTracesSampler sampler = new SentryTracesSampler();

    @Nested
    class API_요청은_기본_샘플레이트에_맡긴다 {

        @Test
        void api_프리픽스_요청은_null을_돌려준다() {
            // given
            SamplingContext context = httpContext("GET", "/api/reviews/today");

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isNull();
        }

        @Test
        void api_하위_경로_전체가_해당된다() {
            // given
            SamplingContext context = httpContext("POST", "/api/quiz-folders/42/quizzes");

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isNull();
        }
    }

    @Nested
    class API_밖_요청은_기록하지_않는다 {

        @Test
        void 프로메테우스_스크래핑은_0이다() {
            // given
            SamplingContext context = httpContext("GET", "/actuator/prometheus");

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isEqualTo(0.0);
        }

        @Test
        void 봇_스캔_경로는_0이다() {
            // given
            SamplingContext context = httpContext("GET", "/.env.bak");

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isEqualTo(0.0);
        }

        @Test
        void 루트_경로는_0이다() {
            // given
            SamplingContext context = httpContext("GET", "/");

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isEqualTo(0.0);
        }

        @Test
        void api로_시작하는_척하는_경로는_프리픽스가_정확히_맞아야_한다() {
            // given — "/apiary" 같은 경로가 "/api/"로 오인되면 안 된다
            SamplingContext context = httpContext("GET", "/apiary");

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isEqualTo(0.0);
        }
    }

    @Nested
    class HTTP_요청이_아닌_트랜잭션 {

        @Test
        void 요청_컨텍스트가_없으면_기본_샘플레이트에_맡긴다() {
            // given — 수동으로 시작한 트랜잭션은 request가 없다
            SamplingContext context = new SamplingContext(
                    new TransactionContext("manual", "task"), null, null, null);

            // when
            Double rate = sampler.sample(context);

            // then
            assertThat(rate).isNull();
        }
    }

    // SentryTracingFilter가 하는 것과 같은 모양으로 컨텍스트를 만든다: 커스텀 컨텍스트의 "request" 키에 서블릿 요청.
    private static SamplingContext httpContext(String method, String uri) {
        CustomSamplingContext custom = new CustomSamplingContext();
        custom.set("request", new MockHttpServletRequest(method, uri));
        return new SamplingContext(new TransactionContext(method + " " + uri, "http.server"), custom, null, null);
    }
}
