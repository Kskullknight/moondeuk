package kr.moondeuk.api.credit.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.moondeuk.api.credit.api.dto.CreditHistoryResponse;
import kr.moondeuk.api.credit.application.CreditService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "구독·크레딧", description = "플랜과 생성 재화(버킷별 크레딧 잔액) 조회")
@RestController
@RequiredArgsConstructor
public class CreditController {

    // 사용량 화면(잔액+내역)용 — 내역은 최근 50건이면 충분하다(페이지네이션 없음).
    private static final int HISTORY_LIMIT = 50;

    private final CreditService creditService;

    @Operation(summary = "내 크레딧 잔액·내역 조회",
            description = "유효기간 없는 크레딧 잔액과 최근 적립·차감 내역(최신순 50건, 버킷 포함)을 반환한다. 버킷별 잔액은 entitlement 를 쓴다.")
    @GetMapping("/api/members/me/credits")
    public CreditHistoryResponse getCredits(@AuthenticationPrincipal Jwt jwt) {
        return CreditHistoryResponse.of(
                creditService.balances(jwt.getSubject()).purchased(),
                creditService.recentTransactions(jwt.getSubject(), HISTORY_LIMIT));
    }
}
