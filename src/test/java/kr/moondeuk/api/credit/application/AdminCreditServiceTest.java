package kr.moondeuk.api.credit.application;

import kr.moondeuk.api.credit.domain.ReasonCode;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminCreditServiceTest extends AbstractApiIntegrationTest {

    @Autowired
    AdminCreditService adminCreditService;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private int balanceOf(String memberId) {
        Integer b = jdbcTemplate.queryForObject(
                "SELECT balance FROM member_credit WHERE member_id = ?", Integer.class, memberId);
        return b == null ? 0 : b;
    }

    private AdminGrantCommand cmd(String memberId, int amount, String refId, String message) {
        return new AdminGrantCommand(memberId, amount, ReasonCode.GOODWILL, "베타 피드백 감사",
                refId, message, "admin-fixture");
    }

    @Test
    void 증정하면_원장과_잔액과_detail이_함께_기록된다() throws Exception {
        String memberId = subjectOf(login("credit-" + UUID.randomUUID()));
        int before = balanceOf(memberId);
        String refId = UUID.randomUUID().toString();

        GrantResult result = adminCreditService.grant(cmd(memberId, 10, refId, "고마워요"));

        assertThat(result.granted()).isTrue();
        assertThat(result.balanceAfter()).isEqualTo(before + 10);
        Long txId = jdbcTemplate.queryForObject(
                "SELECT id FROM credit_transaction WHERE type = 'ADMIN_GRANT' AND ref_id = ?",
                Long.class, refId);
        String message = jdbcTemplate.queryForObject(
                "SELECT display_message FROM credit_grant_detail WHERE credit_transaction_id = ?",
                String.class, txId);
        assertThat(message).isEqualTo("고마워요");
    }

    @Test
    void 같은_refId_재증정은_멱등이라_이중지급되지_않는다() throws Exception {
        String memberId = subjectOf(login("credit-" + UUID.randomUUID()));
        int before = balanceOf(memberId);
        String refId = UUID.randomUUID().toString();

        adminCreditService.grant(cmd(memberId, 10, refId, "고마워요"));
        GrantResult second = adminCreditService.grant(cmd(memberId, 10, refId, "고마워요"));

        assertThat(second.granted()).isFalse();
        assertThat(balanceOf(memberId)).isEqualTo(before + 10);
        Integer detailCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_grant_detail d "
                        + "JOIN credit_transaction t ON t.id = d.credit_transaction_id "
                        + "WHERE t.ref_id = ?", Integer.class, refId);
        assertThat(detailCount).isEqualTo(1);
    }

    @Test
    void 상한_초과_증정은_거부된다() throws Exception {
        String memberId = subjectOf(login("credit-" + UUID.randomUUID()));

        assertThatThrownBy(() -> adminCreditService.grant(
                cmd(memberId, 16, UUID.randomUUID().toString(), "너무 많음")))
                .isInstanceOf(InvalidAdminGrantException.class);
    }

    @Test
    void 영이하_증정은_거부된다() throws Exception {
        String memberId = subjectOf(login("credit-" + UUID.randomUUID()));

        assertThatThrownBy(() -> adminCreditService.grant(
                cmd(memberId, 0, UUID.randomUUID().toString(), "영")))
                .isInstanceOf(InvalidAdminGrantException.class);
    }

    @Test
    void 역분개로_잘못준_증정을_되돌린다() throws Exception {
        String memberId = subjectOf(login("credit-" + UUID.randomUUID()));
        int before = balanceOf(memberId);
        adminCreditService.grant(cmd(memberId, 10, UUID.randomUUID().toString(), "실수 증정"));
        assertThat(balanceOf(memberId)).isEqualTo(before + 10);

        GrantResult result = adminCreditService.reverse(
                memberId, 10, UUID.randomUUID().toString(), "중복 지급 정정", "admin-fixture");

        assertThat(result.granted()).isTrue();
        assertThat(balanceOf(memberId)).isEqualTo(before);
        Integer corrections = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM credit_grant_detail WHERE reason_code = 'CORRECTION'",
                Integer.class);
        assertThat(corrections).isEqualTo(1);
    }
}
