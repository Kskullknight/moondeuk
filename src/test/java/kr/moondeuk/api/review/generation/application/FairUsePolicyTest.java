package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.exception.FairUseExceededException;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 일일 공정사용 가드(2026-10 개편) — 토큰 상한 철폐 후 유일한 생성량 방어선. 기준일은 KST 자정 리셋이다.
class FairUsePolicyTest {

    private final QuizGenerationJobRepository jobRepository = mock(QuizGenerationJobRepository.class);
    // 고정 클럭 — UTC 2026-10-06T20:00 = KST 2026-10-07 05:00
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-06T20:00:00Z"), ZoneOffset.UTC);
    private final FairUsePolicy policy = new FairUsePolicy(jobRepository, clock, 50);

    @Test
    @DisplayName("금일 사용 + 요청이 한도 이내면 통과한다 (딱 한도까지 허용)")
    void withinLimit_passes() {
        when(jobRepository.countFilesStartedSince(eq("m1"), any())).thenReturn(45);

        assertThatCode(() -> policy.check("m1", 5)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("금일 사용 + 요청이 한도를 넘으면 한도·사용량·요청량을 실어 거절한다")
    void overLimit_throwsWithDetails() {
        when(jobRepository.countFilesStartedSince(eq("m1"), any())).thenReturn(48);

        assertThatThrownBy(() -> policy.check("m1", 3))
                .isInstanceOfSatisfying(FairUseExceededException.class, e -> {
                    assertThat(e.limit()).isEqualTo(50);
                    assertThat(e.used()).isEqualTo(48);
                    assertThat(e.requested()).isEqualTo(3);
                });
    }

    @Test
    @DisplayName("집계 기준 시각은 KST 자정이다 — UTC 자정이 아니다")
    void countsSinceKstMidnight() {
        when(jobRepository.countFilesStartedSince(any(), any())).thenReturn(0);

        policy.check("m1", 1);

        // KST 2026-10-07 00:00 = UTC 2026-10-06 15:00
        verify(jobRepository).countFilesStartedSince("m1", Instant.parse("2026-10-06T15:00:00Z"));
    }

    @Test
    @DisplayName("KST 자정 직전과 직후는 다른 날로 집계한다")
    void kstMidnightBoundary() {
        // KST 2026-10-07 23:59:59 (UTC 10-07 14:59:59) → 기준일은 10-07
        FairUsePolicy beforeMidnight = new FairUsePolicy(jobRepository,
                Clock.fixed(Instant.parse("2026-10-07T14:59:59Z"), ZoneOffset.UTC), 50);
        // KST 2026-10-08 00:00:00 (UTC 10-07 15:00:00) → 기준일이 10-08 로 리셋
        FairUsePolicy afterMidnight = new FairUsePolicy(jobRepository,
                Clock.fixed(Instant.parse("2026-10-07T15:00:00Z"), ZoneOffset.UTC), 50);
        when(jobRepository.countFilesStartedSince(any(), any())).thenReturn(0);

        beforeMidnight.check("m1", 1);
        afterMidnight.check("m1", 1);

        verify(jobRepository).countFilesStartedSince("m1", Instant.parse("2026-10-06T15:00:00Z"));
        verify(jobRepository).countFilesStartedSince("m1", Instant.parse("2026-10-07T15:00:00Z"));
    }

    @Test
    @DisplayName("한도가 0 이하면 기동 시 예외를 던진다")
    void invalidLimit_throwsAtConstruction() {
        assertThatThrownBy(() -> new FairUsePolicy(jobRepository, clock, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
