package kr.moondeuk.api.shared.logging;

import com.p6spy.engine.spy.P6DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DataSource 를 p6spy 로 감싸 Sentry db span 을 켜는 BeanPostProcessor.
 * 빈 등록 조건(sentry.jdbc.tracing-enabled=true)은 @ConditionalOnProperty 가 담당하므로,
 * 여기서는 등록됐을 때의 래핑 동작만 검증한다.
 */
class DataSourceP6SpyWrapperTest {

    private final DataSourceP6SpyWrapper wrapper = new DataSourceP6SpyWrapper();

    @Test
    void DataSource_빈은_P6DataSource로_감싼다() {
        // given
        DataSource original = Mockito.mock(DataSource.class);

        // when
        Object result = wrapper.postProcessAfterInitialization(original, "dataSource");

        // then
        assertThat(result).isInstanceOf(P6DataSource.class);
    }

    @Test
    void 이미_감싼_DataSource는_다시_감싸지_않는다() {
        // given — 중복 프록시(span 중복)를 막는다
        P6DataSource alreadyWrapped = new P6DataSource(Mockito.mock(DataSource.class));

        // when
        Object result = wrapper.postProcessAfterInitialization(alreadyWrapped, "dataSource");

        // then
        assertThat(result).isSameAs(alreadyWrapped);
    }

    @Test
    void DataSource가_아닌_빈은_그대로_돌려준다() {
        // given
        Object other = new Object();

        // when
        Object result = wrapper.postProcessAfterInitialization(other, "someOtherBean");

        // then
        assertThat(result).isSameAs(other);
    }
}
