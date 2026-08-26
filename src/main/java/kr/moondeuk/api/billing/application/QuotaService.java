package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.application.dto.QuotaStatus;
import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import kr.moondeuk.api.billing.exception.GenerationQuotaExceededException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.YearMonth;
import java.time.ZoneId;

// 구독 회원 전용 월간 파일 한도 — 무료 회원은 크레딧(credit 모듈)으로 게이트된다(DEV-432).
// 한도 단위는 파일(문서) 수 — 원가 계측과 1:1. 적립은 생성에 성공한 파일만 한다.
@Service
@RequiredArgsConstructor
public class QuotaService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final GenerationUsageRepository usageRepository;
    private final BillingProperties properties;

    public void checkGenerationAllowed(String memberId, int requestedFileCount) {
        QuotaStatus status = premiumStatus(memberId);
        if (status.used() + requestedFileCount > status.limit()) {
            throw new GenerationQuotaExceededException(status.used(), status.limit(), requestedFileCount);
        }
    }

    public void recordFilesProcessed(String memberId, int fileCount) {
        usageRepository.addFileCount(memberId, currentMonth(), fileCount);
    }

    public QuotaStatus premiumStatus(String memberId) {
        return new QuotaStatus(
                properties.quota().premiumMonthlyFiles(),
                usageRepository.findFileCount(memberId, currentMonth()));
    }

    private String currentMonth() {
        return YearMonth.now(KST).toString(); // 'yyyy-MM'
    }
}
