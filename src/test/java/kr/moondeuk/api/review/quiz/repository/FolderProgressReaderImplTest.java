package kr.moondeuk.api.review.quiz.repository;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCard;
import kr.moondeuk.api.review.reviewcard.domain.ReviewCardState;
import kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import kr.moondeuk.api.support.AbstractPersistenceTest;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

// 진척도(DEV-412): progressSum = Σ min(max_stability / 7, 1). max_stability 는 역대 최고값이라
// AGAIN 으로 현재 stability 가 깎여도 진척도는 유지된다(단조 증가).
class FolderProgressReaderImplTest extends AbstractPersistenceTest {

    static final Instant DUE = Instant.parse("2026-07-23T09:00:00Z");

    @Autowired
    FolderProgressReader reader;

    @Autowired
    QuizFolderRepository folderRepository;

    @Autowired
    ReviewCardRepository cardRepository;

    @Autowired
    TestEntityManager em;

    @Test
    void 부분_점수와_상한을_퀴즈별로_합산한다() {
        // given — 퀴즈 4개: ① S=3.5(→0.5) ② S=7(→1.0 경계) ③ S=500(→1.0 상한) ④ 미복습(→제외)
        QuizFolder folder = folder("member-1", 4);
        List<String> ids = quizIds(folder);
        saveCard(ids.get(0), 3.5);
        saveCard(ids.get(1), 7.0);
        saveCard(ids.get(2), 500.0);
        saveCard(ids.get(3), null); // 첫 복습 전 — stability 없음

        // when
        List<FolderProgressRow> rows = reader.progressSumsByMember("member-1");

        // then — 0.5 + 1.0 + 1.0 = 2.5
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).folderId()).isEqualTo(folder.getId());
        assertThat(rows.get(0).progressSum()).isEqualTo(2.5, within(1e-9));
    }

    @Test
    void 단건_조회도_같은_기준으로_합산하고_카드가_없으면_0이다() {
        // given
        QuizFolder folder = folder("member-1", 2);
        saveCard(quizIds(folder).get(0), 3.5);
        QuizFolder empty = folder("member-1", 1);

        // when & then
        assertThat(reader.progressSum(folder.getId())).isEqualTo(0.5, within(1e-9));
        assertThat(reader.progressSum(empty.getId())).isZero();
    }

    @Test
    void AGAIN으로_stability가_떨어져도_진척도는_유지된다() {
        // given — S=10 도달 후 AGAIN 으로 S=2 로 하락(재저장 = updateFrom 경로)
        QuizFolder folder = folder("member-1", 1);
        String quizId = quizIds(folder).get(0);
        saveCard(quizId, 10.0);
        saveCard(quizId, 2.0); // max_stability 는 10 유지

        // when & then — min(10/7, 1) = 1.0 (현재값 2 였다면 2/7 이었을 것)
        assertThat(reader.progressSum(folder.getId())).isEqualTo(1.0, within(1e-9));
    }

    @Test
    void 삭제된_퀴즈는_진척도_계산에서_제외한다() {
        // given — S=500 도달 후 퀴즈 삭제
        QuizFolder folder = folder("member-1", 2);
        String removedId = quizIds(folder).get(0);
        saveCard(removedId, 500.0);

        folder.removeQuiz(removedId);
        folderRepository.save(folder);

        // when
        List<FolderProgressRow> rows = reader.progressSumsByMember("member-1");

        // then
        assertThat(rows).isEmpty();
    }

    @Test
    void 타인의_폴더는_포함하지_않는다() {
        // given
        QuizFolder others = folder("member-2", 1);
        saveCard(quizIds(others).get(0), 500.0);

        // when & then
        assertThat(reader.progressSumsByMember("member-1")).isEmpty();
    }

    private QuizFolder folder(String memberId, int quizCount) {
        List<QuizCommand> commands = java.util.stream.IntStream.range(0, quizCount)
                .mapToObj(i -> new QuizCommand("q" + i, "a" + i,
                        List.of("a" + i, "b" + i, "c" + i, "d" + i)))
                .toList();
        QuizFolder folder = QuizFolder.create(memberId, SourceType.FILE, "file-1", "노트", commands).folder();
        folderRepository.save(folder);
        return folder;
    }

    private List<String> quizIds(QuizFolder folder) {
        return folder.getQuizzes().stream().map(q -> q.getId()).toList();
    }

    private void saveCard(String quizId, Double stability) {
        cardRepository.save(ReviewCard.reconstitute(quizId, stability, stability == null ? null : 5.0,
                ReviewCardState.REVIEW, DUE, null));
        em.flush();
    }
}
