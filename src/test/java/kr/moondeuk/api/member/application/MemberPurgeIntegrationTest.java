package kr.moondeuk.api.member.application;

import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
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

    @Autowired
    TopicRepository topicRepository;

    @Autowired
    ConceptRepository conceptRepository;

    @Autowired
    FolderReportRepository folderReportRepository;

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

    // DEV-626: 주제·개념·획독 기록은 FK 가 없어 폴더 cascade 로 지워지지 않는다. purge 가 직접 지워야 하며,
    // 소프트 삭제된 폴더의 행도 포함한다(원문 source_text 가 DB 에 남으면 안 됨).
    @Test
    void 회원을_purge하면_주제_개념_획독_기록도_소프트_삭제_폴더_포함_전부_지운다() throws Exception {
        // given — 탈퇴 회원 A: 활성 폴더 + 소프트 삭제 폴더 / 다른 회원 B: 그대로 남아야 함
        String tokenA = login("purge-report-a");
        String tokenB = login("purge-report-b");
        String memberIdA = subjectOf(tokenA);
        String memberIdB = subjectOf(tokenB);
        QuizFolder active = seedFolder(memberIdA);
        QuizFolder deleted = seedFolder(memberIdA);
        quizFolderRepository.delete(deleted);
        QuizFolder other = seedFolder(memberIdB);
        String topicActive = seedReportRows(active.getId());
        String topicDeleted = seedReportRows(deleted.getId());
        String topicOther = seedReportRows(other.getId());
        mockMvc.perform(delete("/api/members/me")
                .header("Authorization", "Bearer " + tokenA)).andExpect(status().isNoContent());
        backdateDeletedAt(memberIdA, 31);

        // when
        purgeService.purgeMember(memberIdA, Instant.now().minus(Duration.ofDays(30)));

        // then — A 의 두 폴더에 달린 행은 0, B 는 그대로
        for (String folderId : List.of(active.getId(), deleted.getId())) {
            assertThat(countBy("topic", "folder_id", folderId)).as("topic " + folderId).isZero();
            assertThat(countBy("folder_report", "folder_id", folderId)).as("folder_report " + folderId).isZero();
        }
        assertThat(countBy("concept", "topic_id", topicActive)).isZero();
        assertThat(countBy("concept", "topic_id", topicDeleted)).isZero();
        assertThat(countBy("topic", "folder_id", other.getId())).isEqualTo(1);
        assertThat(countBy("concept", "topic_id", topicOther)).isEqualTo(1);
        assertThat(countBy("folder_report", "folder_id", other.getId())).isEqualTo(1);
    }

    private QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(
                memberId, SourceType.FILE, "seed-file-1", "리포트 폴더",
                List.of(new QuizCommand("퀴즈?", "정답",
                        List.of("정답", "오답1", "오답2", "오답3")))).folder();
        quizFolderRepository.save(folder);
        return folder;
    }

    private String seedReportRows(String folderId) {
        Topic topic = Topic.create(folderId, "seed-file-1", 0, "주제", "원문", KnowledgeType.FACT, Instant.now());
        topicRepository.saveAll(List.of(topic));
        conceptRepository.saveAll(List.of(Concept.create(topic.getId(), "개념", "정의", Instant.now())));
        folderReportRepository.save(FolderReport.start(folderId, 1, Instant.now()));
        return topic.getId();
    }

    private int countBy(String table, String column, String value) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, value);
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
