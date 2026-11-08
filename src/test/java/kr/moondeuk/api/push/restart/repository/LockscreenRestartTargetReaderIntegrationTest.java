package kr.moondeuk.api.push.restart.repository;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewlog.domain.Grade;
import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;
import kr.moondeuk.api.review.reviewlog.repository.ReviewLogRepository;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 다른 테스트가 "지금" 시각 회원을 남기므로 단언은 이 테스트가 심은 회원만 본다. */
class LockscreenRestartTargetReaderIntegrationTest extends AbstractPersistenceTest {

    static final Instant SINCE = Instant.parse("2020-01-01T00:00:00Z");
    static final Instant RECENT = SINCE.plusSeconds(3600);
    static final Instant OLD = SINCE.minusSeconds(3600);

    @Autowired
    LockscreenRestartTargetReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewLogRepository logRepository;

    @Autowired
    TestEntityManager em;

    @Test
    void 최근_채점한_유저는_대상이다() {
        seedMember("r-reviewed");
        seedToken("r-reviewed-t", "r-reviewed", "LA_RESTART", OLD);
        saveLog(seedFolder("r-reviewed").getQuizzes().get(0).getId(), RECENT);
        em.flush();

        assertThat(reader.findTargetMemberIds(SINCE)).contains("r-reviewed");
    }

    @Test
    void 채점이_없어도_토큰이_최근이면_대상이다() {
        seedMember("r-new");
        seedToken("r-new-t", "r-new", "LA_RESTART", RECENT);
        em.flush();

        assertThat(reader.findTargetMemberIds(SINCE)).contains("r-new");
    }

    @Test
    void 채점과_토큰이_모두_14일_넘으면_제외한다() {
        seedMember("r-stale");
        seedToken("r-stale-t", "r-stale", "LA_RESTART", OLD);
        saveLog(seedFolder("r-stale").getQuizzes().get(0).getId(), OLD);
        em.flush();

        assertThat(reader.findTargetMemberIds(SINCE)).doesNotContain("r-stale");
    }

    @Test
    void 탈퇴_유저는_제외한다() {
        seedMember("r-gone");
        seedToken("r-gone-t", "r-gone", "LA_RESTART", RECENT);
        em.getEntityManager().createNativeQuery("UPDATE member SET deleted_at = :at WHERE member_id = 'r-gone'")
                .setParameter("at", RECENT)
                .executeUpdate();
        em.flush();

        assertThat(reader.findTargetMemberIds(SINCE)).doesNotContain("r-gone");
    }

    @Test
    void LA_START만_있는_유저는_제외한다() {
        seedMember("r-old-app");
        seedToken("r-old-app-t", "r-old-app", "LA_START", RECENT);
        em.flush();

        assertThat(reader.findTargetMemberIds(SINCE)).doesNotContain("r-old-app");
    }

    @Test
    void 토큰이_2개여도_멤버는_한번만_나온다() {
        seedMember("r-two");
        seedToken("r-two-t1", "r-two", "LA_RESTART", RECENT);
        seedToken("r-two-t2", "r-two", "LA_RESTART", RECENT);
        em.flush();

        List<String> ids = reader.findTargetMemberIds(SINCE);

        assertThat(ids.stream().filter("r-two"::equals)).hasSize(1);
    }

    @Test
    void 알림을_끈_유저도_대상이다() {
        seedMember("r-muted");
        seedToken("r-muted-t", "r-muted", "LA_RESTART", RECENT);
        em.getEntityManager().createNativeQuery(
                        "INSERT INTO reminder_setting (member_id, enabled, updated_at) VALUES ('r-muted', 0, :at)")
                .setParameter("at", RECENT)
                .executeUpdate();
        em.flush();

        assertThat(reader.findTargetMemberIds(SINCE)).contains("r-muted");
    }

    @Test
    void 퀴즈의_폴더를_찾는다() {
        seedMember("r-folder");
        QuizFolder folder = seedFolder("r-folder");
        em.flush();

        assertThat(reader.findFolderId(folder.getQuizzes().get(0).getId())).contains(folder.getId());
    }

    private void seedMember(String memberId) {
        em.getEntityManager().createNativeQuery(
                        "INSERT INTO member (member_id, provider, external_subject, email, onboard_completed, created_at) "
                                + "VALUES (:id, 'GOOGLE', :id, :email, 1, :createdAt)")
                .setParameter("id", memberId)
                .setParameter("email", memberId + "@test.local")
                .setParameter("createdAt", OLD)
                .executeUpdate();
    }

    private void seedToken(String token, String memberId, String kind, Instant updatedAt) {
        em.getEntityManager().createNativeQuery(
                        "INSERT INTO push_token (token, member_id, platform, kind, updated_at) "
                                + "VALUES (:token, :id, 'IOS', :kind, :updatedAt)")
                .setParameter("token", token)
                .setParameter("id", memberId)
                .setParameter("kind", kind)
                .setParameter("updatedAt", updatedAt)
                .executeUpdate();
    }

    private QuizFolder seedFolder(String memberId) {
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "노트",
                List.of(new QuizCommand("q", "a", List.of("a", "b", "c", "d")))).folder();
        folderRepository.save(folder);
        return folder;
    }

    private void saveLog(String quizId, Instant reviewedAt) {
        logRepository.save(ReviewLog.of(quizId, Grade.GOOD, reviewedAt, reviewedAt));
    }
}
