package kr.moondeuk.api.billing.application;

import kr.moondeuk.api.billing.application.dto.QuotaStatus;
import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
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

    // 이번 요청 전체를 월쿼터로 감당할 수 있는지 — 소진 시 팩 크레딧 폴백(약관 제5조의2③) 분기용.
    // 쿼터 초과가 403으로 끝나던 checkGenerationAllowed는 폴백 도입으로 도달 불가가 되어 제거했다.
    public boolean hasCapacity(String memberId, int requestedFileCount) {
        QuotaStatus status = premiumStatus(memberId);
        return status.used() + requestedFileCount <= status.limit();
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
