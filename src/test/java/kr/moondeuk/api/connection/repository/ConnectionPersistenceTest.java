package kr.moondeuk.api.connection.repository;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionOauthState;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import kr.moondeuk.api.support.AbstractIntegrationTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import({NotionConnectionRepositoryImpl.class, NotionPageRepositoryImpl.class, NotionOauthStateRepositoryImpl.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ConnectionPersistenceTest extends AbstractIntegrationTest {

    @Autowired
    NotionConnectionRepositoryImpl connectionRepository;

    @Autowired
    NotionPageRepositoryImpl pageRepository;

    @Autowired
    NotionOauthStateRepositoryImpl oauthStateRepository;

    @Autowired
    NotionConnectionJpaRepository connectionJpaRepository;

    NotionConnection saveConnection(String memberId, String workspaceId) {
        return connectionRepository.save(
                NotionConnection.connect(memberId, workspaceId, "워크스페이스", "bot-1", "token-1"));
    }

    @Nested
    class 커넥션_저장과_조회 {

        @Test
        void 회원과_워크스페이스로_커넥션을_조회한다() {
            // given
            NotionConnection saved = saveConnection("member-1", "ws-1");

            // when
            Optional<NotionConnection> found =
                    connectionRepository.findByMemberIdAndWorkspaceId("member-1", "ws-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getId()).isEqualTo(saved.getId());
        }

        @Test
        void 회원의_커넥션_전체를_조회한다() {
            // given
            saveConnection("member-1", "ws-1");
            saveConnection("member-1", "ws-2");
            saveConnection("member-2", "ws-3");

            // when
            List<NotionConnection> found = connectionRepository.findAllByMemberId("member-1");

            // then
            assertThat(found).hasSize(2);
        }

        @Test
        void 같은_회원이_같은_워크스페이스를_두_번_저장하면_유니크_제약에_걸린다() {
            // given
            saveConnection("member-1", "ws-1");

            // when & then
            connectionRepository.save(
                    NotionConnection.connect("member-1", "ws-1", "다른이름", "bot-2", "token-2"));
            assertThatThrownBy(connectionJpaRepository::flush)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Nested
    class 수집_시작_마킹 {

        @Test
        void 수집중이_아니면_IN_PROGRESS으로_바꾸고_1을_반환한다() {
            // given
            NotionConnection saved = saveConnection("member-1", "ws-1");

            // when
            int updated = connectionRepository.markSyncing(saved.getId());

            // then
            assertThat(updated).isEqualTo(1);
            assertThat(connectionRepository.findById(saved.getId()).orElseThrow().getSyncStatus())
                    .isEqualTo(SyncStatus.IN_PROGRESS);
        }

        @Test
        void 이미_IN_PROGRESS이면_0을_반환한다() {
            // given
            NotionConnection saved = saveConnection("member-1", "ws-1");
            connectionRepository.markSyncing(saved.getId());

            // when
            int updated = connectionRepository.markSyncing(saved.getId());

            // then
            assertThat(updated).isEqualTo(0);
        }

        @Test
        void 잔류한_IN_PROGRESS을_전부_FAILED로_정리한다() {
            // given
            NotionConnection syncing = saveConnection("member-1", "ws-1");
            NotionConnection idle = saveConnection("member-1", "ws-2");
            connectionRepository.markSyncing(syncing.getId());

            // when
            connectionRepository.markAllSyncingAsFailed();

            // then
            assertThat(connectionRepository.findById(syncing.getId()).orElseThrow().getSyncStatus())
                    .isEqualTo(SyncStatus.FAILED);
            assertThat(connectionRepository.findById(idle.getId()).orElseThrow().getSyncStatus())
                    .isEqualTo(SyncStatus.NEVER_SYNCED);
        }
    }

    @Nested
    class 페이지_전체_교체 {

        @Test
        void 기존_페이지를_전부_지우고_새_페이지로_교체한다() {
            // given
            NotionConnection connection = saveConnection("member-1", "ws-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "old-1", null, "옛 페이지")));

            // when
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "new-1", null, "새 페이지"),
                    NotionPage.of(connection.getId(), "new-2", "new-1", "새 표")));

            // then
            List<NotionPage> pages = pageRepository.findAllByConnectionId(connection.getId());
            assertThat(pages).hasSize(2);
            assertThat(pages).extracting(NotionPage::getNotionPageId)
                    .containsExactlyInAnyOrder("new-1", "new-2");
        }

        @Test
        void 다른_커넥션의_페이지는_건드리지_않는다() {
            // given
            NotionConnection mine = saveConnection("member-1", "ws-1");
            NotionConnection other = saveConnection("member-2", "ws-2");
            pageRepository.replaceAllForConnection(other.getId(), List.of(
                    NotionPage.of(other.getId(), "other-1", null, "남의 페이지")));

            // when
            pageRepository.replaceAllForConnection(mine.getId(), List.of(
                    NotionPage.of(mine.getId(), "mine-1", null, "내 페이지")));

            // then
            assertThat(pageRepository.findAllByConnectionId(other.getId())).hasSize(1);
        }

        @Test
        void 커넥션이_삭제되면_페이지도_함께_삭제된다() {
            // given
            NotionConnection connection = saveConnection("member-1", "ws-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", null, "공부 노트")));

            // when
            connectionJpaRepository.deleteById(connection.getId());
            connectionJpaRepository.flush();

            // then
            assertThat(pageRepository.findAllByConnectionId(connection.getId())).isEmpty();
        }

        @Test
        void 커넥션과_노션_페이지_id로_단건을_조회한다() {
            // given
            NotionConnection connection = saveConnection("member-1", "ws-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", null, "공부 노트")));

            // when
            Optional<NotionPage> found =
                    pageRepository.findByConnectionIdAndNotionPageId(connection.getId(), "page-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getTitle()).isEqualTo("공부 노트");
        }
    }

    @Nested
    class OAuth_state_소비 {

        @Test
        void consume하면_state를_반환하고_행은_삭제된다() {
            // given
            NotionOauthState state = oauthStateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(10)));

            // when
            Optional<NotionOauthState> consumed = oauthStateRepository.consume(state.getState());

            // then
            assertThat(consumed).isPresent();
            assertThat(consumed.get().getMemberId()).isEqualTo("member-1");
            assertThat(oauthStateRepository.consume(state.getState())).isEmpty();
        }

        @Test
        void 없는_state를_consume하면_빈_값을_반환한다() {
            // when & then
            assertThat(oauthStateRepository.consume("unknown-state")).isEmpty();
        }

        @Test
        void 만료된_state만_정리한다() {
            // given
            NotionOauthState expired = oauthStateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(-1)));
            NotionOauthState valid = oauthStateRepository.save(
                    NotionOauthState.issue("member-1", Duration.ofMinutes(10)));

            // when
            oauthStateRepository.deleteAllExpired(Instant.now());

            // then
            assertThat(oauthStateRepository.consume(expired.getState())).isEmpty();
            assertThat(oauthStateRepository.consume(valid.getState())).isPresent();
        }
    }
}
