package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.review.generation.exception.FairUseExceededException;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

// 일일 공정사용 가드(2026-10 개편) — 토큰 상한 철폐·프리미엄 무제한 전환 후 유일한 생성량 방어선.
// "무제한"은 정상 학습 사용에 대한 약속이고, 이 한도는 스크립트성 남용만 막는다(기본 50파일/일 — 정상 사용자는 닿지 않음).
// 기준일은 사용자 체감(KST 자정 리셋), 집계는 잡 파일 수(실패·환불 무관 — 시도 자체를 센다).
@Component
public class FairUsePolicy {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final QuizGenerationJobRepository jobRepository;
    private final Clock clock;
    private final int dailyFileLimit;

    public FairUsePolicy(QuizGenerationJobRepository jobRepository, Clock clock,
                         @Value("${app.credit.fair-use-daily-files}") int dailyFileLimit) {
        if (dailyFileLimit <= 0) {
            throw new IllegalArgumentException("app.credit.fair-use-daily-files는 1 이상이어야 합니다: " + dailyFileLimit);
        }
        this.jobRepository = jobRepository;
        this.clock = clock;
        this.dailyFileLimit = dailyFileLimit;
    }

    // 검사와 잡 기록이 원자적이지 않아 동시 요청이 한도를 수 파일 넘길 수 있다 — 남용 방어선이라 수용한다.
    public void check(String memberId, int requestedFiles) {
        Instant dayStart = LocalDate.ofInstant(clock.instant(), KST).atStartOfDay(KST).toInstant();
        int used = jobRepository.countFilesStartedSince(memberId, dayStart);
        if (used + requestedFiles > dailyFileLimit) {
            throw new FairUseExceededException(dailyFileLimit, used, requestedFiles);
        }
    }
}
