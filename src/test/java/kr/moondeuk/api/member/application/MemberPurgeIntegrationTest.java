package kr.moondeuk.api.member.application;

import kr.moondeuk.api.member.infrastructure.persistence.MemberJpaRepository;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderJpaRepository;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberPurgeIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    MemberPurgeService purgeService;

    @Autowired
    MemberPurgeScheduler purgeScheduler;

    @Autowired
    MemberJpaRepository memberJpaRepository;

    @Autowired
    QuizFolderJpaRepository quizFolderJpaRepository;

    @Autowired
    QuizFolderRepository quizFolderRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    /** 탈퇴 후 31일 백데이트 헬퍼 */
    private void backdateDeletedAt(String memberId, int daysAgo) {
        jdbcTemplate.update("UPDATE member SET deleted_at = ? WHERE member_id = ?",
                java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(daysAgo))), memberId);
    }

    @Test
    void 회원을_purge하면_회원과_관련_데이터가_전부_하드_삭제된다() throws Exception {
        // given — 탈퇴 처리
        String token = login("purge-user-1");
        String memberId = subjectOf(token);

        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());

        // 유예 기간(30일)이 지난 것처럼 백데이트
        backdateDeletedAt(memberId, 31);

        // 탈퇴 시 revoke가 실패해 잔존한 애플 credential 시드 — purge가 마저 지워야 한다
        jdbcTemplate.update(
                "INSERT INTO apple_credential (member_id, refresh_token, created_at) VALUES (?, ?, NOW(6))",
                memberId, "leftover-apple-refresh-token");

        // quiz folder 시드 (ReviewApiIntegrationTest 패턴과 동일)
        QuizFolder folder = QuizFolder.create(
                memberId, SourceType.FILE, "seed-file-1", "테스트 폴더",
                List.of(new QuizCommand("퀴즈?", "정답",
                        List.of("정답", "오답1", "오답2", "오답3")))).folder();
        quizFolderRepository.save(folder);

        // when
        purgeService.purgeMember(memberId, Instant.now().minus(Duration.ofDays(30)));

        // then — 회원 본체 삭제
        assertThat(memberJpaRepository.findById(memberId)).isEmpty();

        // then — 퀴즈 폴더 삭제
        assertThat(quizFolderJpaRepository.findAllByMemberId(memberId)).isEmpty();

        // then — 애플 credential 삭제
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM apple_credential WHERE member_id = ?", Integer.class, memberId))
                .isZero();
    }

    @Test
    void 다른_회원의_데이터는_삭제되지_않는다() throws Exception {
        // given
        String tokenA = login("purge-user-a");
        String tokenB = login("purge-user-b");
        String memberIdA = subjectOf(tokenA);
        String memberIdB = subjectOf(tokenB);

        // A만 탈퇴 후 31일 백데이트
        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + tokenA)).andExpect(status().isNoContent());
        backdateDeletedAt(memberIdA, 31);

        // when — A만 purge
        purgeService.purgeMember(memberIdA, Instant.now().minus(Duration.ofDays(30)));

        // then — B는 그대로
        assertThat(memberJpaRepository.findById(memberIdA)).isEmpty();
        assertThat(memberJpaRepository.findById(memberIdB)).isPresent();
    }

    @Test
    void 데이터가_없는_회원도_purge가_정상_완료된다() throws Exception {
        // given — 탈퇴 후 31일 백데이트
        String token = login("purge-empty-user");
        String memberId = subjectOf(token);

        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());
        backdateDeletedAt(memberId, 31);

        // when & then — 예외 없이 완료
        purgeService.purgeMember(memberId, Instant.now().minus(Duration.ofDays(30)));

        assertThat(memberJpaRepository.findById(memberId)).isEmpty();
    }

    @Test
    void 유예_30일이_지난_회원만_하드_삭제된다() throws Exception {
        String expiredToken = login("purge-expired");
        String recentToken = login("purge-recent");
        String expiredId = subjectOf(expiredToken);
        String recentId = subjectOf(recentToken);
        // 둘 다 탈퇴
        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + expiredToken)).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + recentToken)).andExpect(status().isNoContent());
        // 한 명만 31일 전으로 백데이트
        backdateDeletedAt(expiredId, 31);

        purgeScheduler.purgeExpiredMembers();

        assertThat(memberJpaRepository.findById(expiredId)).isEmpty();
        assertThat(memberJpaRepository.findById(recentId)).isPresent();
    }

    @Test
    void 탈퇴하지_않았거나_유예가_남은_회원은_purge가_무시한다() throws Exception {
        // case 1: 활성 회원 (탈퇴하지 않음)
        String activeToken = login("purge-guard-active");
        String activeId = subjectOf(activeToken);

        // case 2: 최근 탈퇴 회원 (유예 기간이 남아 있음 — deleted_at = now)
        String recentToken = login("purge-guard-recent");
        String recentId = subjectOf(recentToken);
        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + recentToken)).andExpect(status().isNoContent());

        Instant threshold = Instant.now().minus(Duration.ofDays(30));

        // when — 둘 다 purge 시도
        purgeService.purgeMember(activeId, threshold);
        purgeService.purgeMember(recentId, threshold);

        // then — 둘 다 살아 있어야 함
        assertThat(memberJpaRepository.findById(activeId)).isPresent();
        assertThat(memberJpaRepository.findById(recentId)).isPresent();
    }
}
