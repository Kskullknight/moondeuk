package kr.moondeuk.api.league.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.league.application.LeagueCreationService.CreateCommand;
import kr.moondeuk.api.league.application.LeagueCreationService.Created;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueJoinMode;
import kr.moondeuk.api.league.domain.LeagueLifecycle;
import kr.moondeuk.api.league.repository.LeagueParticipantRepository;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.generation.application.ReviewService;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.support.QuizFolderFixtures;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

class LeagueCreationServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-10T00:00:00Z");
    private static final String MEMBER_ID = "member-1";

    private final LeagueRepository leagueRepository = mock(LeagueRepository.class);
    private final LeagueParticipantRepository participantRepository = mock(LeagueParticipantRepository.class);
    private final ReviewService reviewService = mock(ReviewService.class);
    private final LeagueFolderReleaser folderReleaser = mock(LeagueFolderReleaser.class);
    private final QuizFolderRepository quizFolderRepository = mock(QuizFolderRepository.class);
    private final LeagueFolderCopier folderCopier = mock(LeagueFolderCopier.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);

    private final LeagueCreationService service = new LeagueCreationService(leagueRepository, participantRepository,
            reviewService, folderReleaser, quizFolderRepository, folderCopier, transactionManager,
            Clock.fixed(NOW, ZoneOffset.UTC), 30, 14, 60, 3);

    /** 바로 시작 2일짜리 — 기존 문제집(folderId)으로 연다. */
    private static CreateCommand fromFolder(String folderId) {
        return new CreateCommand("내 문제집 리그", true, null, NOW.plus(Duration.ofDays(2)), LeagueJoinMode.PUBLIC,
                "개설자", null, null, folderId);
    }

    /** 문항 3개짜리 내 폴더 — generatingJobId 가 있으면 큐 경로가 첫 묶음을 붙인 생성 중 폴더(DEV-694). */
    private static QuizFolder folderWithThreeQuizzes(String generatingJobId) {
        QuizFolder base = QuizFolderFixtures.newFolder(MEMBER_ID, "내 폴더", 3);
        return QuizFolder.reconstitute(base.getId(), MEMBER_ID, base.getSources(), base.getName(), true, false,
                base.getCreatedAt(), base.getUpdatedAt(), base.getQuizzes(), generatingJobId);
    }

    private void given(QuizFolder folder) {
        when(quizFolderRepository.findById(folder.getId())).thenReturn(Optional.of(folder));
    }

    // 생성 중 폴더로 열면 그 순간의 문항만 복사돼 3문항짜리 리그가 열리고 이후 문항은 사본에 반영되지 않는다(DEV-705)
    @Nested
    class 기존_문제집으로_개설 {

        @Test
        void 생성_중인_폴더는_FOLDER_GENERATING_으로_거부하고_사본도_리그도_만들지_않는다() {
            // given
            QuizFolder generating = folderWithThreeQuizzes("job-1");
            given(generating);

            // when & then
            assertThatThrownBy(() -> service.create(MEMBER_ID, fromFolder(generating.getId())))
                    .asInstanceOf(InstanceOfAssertFactories.type(QuizFolderGeneratingException.class))
                    .satisfies(e -> {
                        assertThat(e.folderId()).isEqualTo(generating.getId());
                        assertThat(e.jobId()).isEqualTo("job-1");
                    });
            verify(folderCopier, never()).copyAsLeagueFolder(any(), any(), any());
            verify(leagueRepository, never()).save(any());
            verify(participantRepository, never()).save(any());
        }

        @Test
        void 문항이_아직_없는_생성_중_폴더도_빈_폴더_400_이_아니라_FOLDER_GENERATING_이다() {
            // given — 잡 시작 직후, 첫 묶음이 붙기 전
            QuizFolder empty = QuizFolder.createEmpty(MEMBER_ID, "생성 중", List.of(), "job-1");
            given(empty);

            // when & then
            assertThatThrownBy(() -> service.create(MEMBER_ID, fromFolder(empty.getId())))
                    .isInstanceOf(QuizFolderGeneratingException.class);
        }

        @Test
        void 생성이_끝난_폴더는_사본을_만들어_READY_리그로_연다() {
            // given
            QuizFolder finished = folderWithThreeQuizzes(null);
            given(finished);
            when(folderCopier.copyAsLeagueFolder(finished.getId(), MEMBER_ID, "내 문제집 리그")).thenReturn("copy-1");

            // when
            Created created = service.create(MEMBER_ID, fromFolder(finished.getId()));

            // then
            assertThat(created.jobId()).isNull();
            ArgumentCaptor<League> saved = ArgumentCaptor.forClass(League.class);
            verify(leagueRepository).save(saved.capture());
            assertThat(saved.getValue().getFolderId()).isEqualTo("copy-1");
            assertThat(saved.getValue().getLifecycle()).isEqualTo(LeagueLifecycle.READY);
        }
    }
}
