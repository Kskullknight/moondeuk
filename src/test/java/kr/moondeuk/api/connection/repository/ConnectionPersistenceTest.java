package kr.moondeuk.api.connection.repository;

import jakarta.persistence.EntityManager;
import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.NotionPage;
import kr.moondeuk.api.connection.domain.SyncStatus;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectionPersistenceTest extends AbstractPersistenceTest {

    @Autowired
    NotionConnectionRepositoryImpl connectionRepository;

    @Autowired
    NotionPageRepositoryImpl pageRepository;

    @Autowired
    NotionConnectionJpaRepository connectionJpaRepository;

    @Autowired
    EntityManager entityManager;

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
                    NotionPage.of(connection.getId(), "old-1", "옛 페이지")));

            // when
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "new-1", "새 페이지"),
                    NotionPage.of(connection.getId(), "new-2", "새 표")));

            // then
            List<NotionPage> pages = pageRepository
                    .findByConnectionId(connection.getId(), 0, 100).getContent();
            assertThat(pages).hasSize(2);
            assertThat(pages).extracting(NotionPage::getNotionPageId)
                    .containsExactlyInAnyOrder("new-1", "new-2");
        }

        @Test
        void 제목_뒤_노션_ID_순으로_정렬해_페이지를_나눈다() {
            // given - 제목이 같아도 순서가 고정되어야 offset 페이지 경계가 흔들리지 않는다
            NotionConnection connection = saveConnection("member-1", "ws-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-c", "나 노트"),
                    NotionPage.of(connection.getId(), "page-b", "가 노트"),
                    NotionPage.of(connection.getId(), "page-a", "나 노트")));

            // when
            Page<NotionPage> first = pageRepository.findByConnectionId(connection.getId(), 0, 2);
            Page<NotionPage> second = pageRepository.findByConnectionId(connection.getId(), 1, 2);

            // then
            assertThat(first.getContent()).extracting(NotionPage::getNotionPageId)
                    .containsExactly("page-b", "page-a");
            assertThat(first.getTotalElements()).isEqualTo(3);
            assertThat(first.hasNext()).isTrue();
            assertThat(second.getContent()).extracting(NotionPage::getNotionPageId)
                    .containsExactly("page-c");
            assertThat(second.hasNext()).isFalse();
        }

        @Test
        void 다른_커넥션의_페이지는_건드리지_않는다() {
            // given
            NotionConnection mine = saveConnection("member-1", "ws-1");
            NotionConnection other = saveConnection("member-2", "ws-2");
            pageRepository.replaceAllForConnection(other.getId(), List.of(
                    NotionPage.of(other.getId(), "other-1", "남의 페이지")));

            // when
            pageRepository.replaceAllForConnection(mine.getId(), List.of(
                    NotionPage.of(mine.getId(), "mine-1", "내 페이지")));

            // then
            assertThat(pageRepository.findByConnectionId(other.getId(), 0, 100).getContent()).hasSize(1);
        }

        @Test
        void 커넥션이_삭제되면_페이지도_함께_삭제된다() {
            // given
            NotionConnection connection = saveConnection("member-1", "ws-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", "공부 노트")));

            // when
            connectionJpaRepository.deleteById(connection.getId());
            connectionJpaRepository.flush();

            // then
            assertThat(pageRepository.findByConnectionId(connection.getId(), 0, 100).getContent()).isEmpty();
        }

        @Test
        void 커넥션과_노션_페이지_id로_단건을_조회한다() {
            // given
            NotionConnection connection = saveConnection("member-1", "ws-1");
            pageRepository.replaceAllForConnection(connection.getId(), List.of(
                    NotionPage.of(connection.getId(), "page-1", "공부 노트")));

            // when
            Optional<NotionPage> found =
                    pageRepository.findByConnectionIdAndNotionPageId(connection.getId(), "page-1");

            // then
            assertThat(found).isPresent();
            assertThat(found.get().getTitle()).isEqualTo("공부 노트");
        }
    }

    @Nested
    class 스키마_정리 {

        @Test
        void notion_page에_parent_id_컬럼이_없다() {
            // given — 평탄 목록 전환(DEV-345) 후속으로 컬럼을 DROP한 스키마

            // when
            Number columnCount = (Number) entityManager.createNativeQuery(
                            "SELECT COUNT(*) FROM information_schema.columns"
                                    + " WHERE table_schema = DATABASE()"
                                    + " AND table_name = 'notion_page' AND column_name = 'parent_id'")
                    .getSingleResult();

            // then
            assertThat(columnCount.intValue()).isZero();
        }

        @Test
        void notion_page에_idx_notion_page_parent_인덱스가_없다() {
            // given — parent_id DROP과 함께 인덱스도 제거된 스키마

            // when
            Number indexCount = (Number) entityManager.createNativeQuery(
                            "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics"
                                    + " WHERE table_schema = DATABASE()"
                                    + " AND table_name = 'notion_page' AND index_name = 'idx_notion_page_parent'")
                    .getSingleResult();

            // then
            assertThat(indexCount.intValue()).isZero();
        }
    }
}
