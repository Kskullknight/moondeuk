package kr.moondeuk.api.credit.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 2026-10 토큰 비례 개편 — 파일당 크레딧 = ⌈토큰÷1만⌉, 최소 1. 경계가 곧 요금표라 경계값을 고정한다.
class CreditPricingTest {

    private final CreditPricing pricing = new CreditPricing(10_000);

    @Test
    @DisplayName("토큰을 못 잰 파일(null)·0 이하도 최소 1크레딧이다")
    void nullOrZero_minimumOneCredit() {
        assertThat(pricing.creditsFor(null)).isEqualTo(1);
        assertThat(pricing.creditsFor(0)).isEqualTo(1);
        assertThat(pricing.creditsFor(-5)).isEqualTo(1);
    }

    @Test
    @DisplayName("올림 경계 — 1만 토큰까지 1크레딧, 1만+1부터 2크레딧")
    void ceilingBoundaries() {
        assertThat(pricing.creditsFor(1)).isEqualTo(1);
        assertThat(pricing.creditsFor(9_999)).isEqualTo(1);
        assertThat(pricing.creditsFor(10_000)).isEqualTo(1);
        assertThat(pricing.creditsFor(10_001)).isEqualTo(2);
        assertThat(pricing.creditsFor(20_000)).isEqualTo(2);
        assertThat(pricing.creditsFor(25_000)).isEqualTo(3);
    }

    @Test
    @DisplayName("환산 비율이 0 이하면 기동 시 예외를 던진다")
    void invalidRatio_throwsAtConstruction() {
        assertThatThrownBy(() -> new CreditPricing(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CreditPricing(-1)).isInstanceOf(IllegalArgumentException.class);
    }
}
