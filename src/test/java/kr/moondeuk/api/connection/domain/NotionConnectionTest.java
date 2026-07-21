package kr.moondeuk.api.connection.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotionConnectionTest {

    NotionConnection connect() {
        return NotionConnection.connect("member-1", "ws-1", "준수의 워크스페이스", "bot-1", "token-1");
    }

    @Nested
    class 연동_생성 {

        @Test
        void 연동하면_ACTIVE_상태와_NEVER_SYNCED_수집상태로_생성된다() {
            // when
            NotionConnection connection = connect();

            // then
            assertThat(connection.getId()).isNotBlank();
            assertThat(connection.getMemberId()).isEqualTo("member-1");
            assertThat(connection.getWorkspaceId()).isEqualTo("ws-1");
            assertThat(connection.getWorkspaceName()).isEqualTo("준수의 워크스페이스");
            assertThat(connection.getBotId()).isEqualTo("bot-1");
            assertThat(connection.getAccessToken()).isEqualTo("token-1");
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.ACTIVE);
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.NEVER_SYNCED);
            assertThat(connection.getLastSyncedAt()).isNull();
        }
    }

    @Nested
    class 재연동 {

        @Test
        void 재연동하면_토큰과_워크스페이스_정보가_교체되고_ACTIVE로_돌아온다() {
            // given
            NotionConnection connection = connect();
            connection.revoke();

            // when
            connection.reconnect("token-2", "바뀐 워크스페이스", "bot-2");

            // then
            assertThat(connection.getAccessToken()).isEqualTo("token-2");
            assertThat(connection.getWorkspaceName()).isEqualTo("바뀐 워크스페이스");
            assertThat(connection.getBotId()).isEqualTo("bot-2");
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.ACTIVE);
        }
    }

    @Nested
    class 수집_상태_전이 {

        @Test
        void 수집을_시작하면_IN_PROGRESS이_된다() {
            // given
            NotionConnection connection = connect();

            // when
            connection.startSync();

            // then
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.IN_PROGRESS);
            assertThat(connection.isSyncing()).isTrue();
        }

        @Test
        void 수집이_완료되면_COMPLETED가_되고_수집시각이_기록된다() {
            // given
            NotionConnection connection = connect();
            connection.startSync();

            // when
            connection.completeSync();

            // then
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.COMPLETED);
            assertThat(connection.getLastSyncedAt()).isNotNull();
        }

        @Test
        void 수집이_실패하면_FAILED가_되고_수집시각은_그대로다() {
            // given
            NotionConnection connection = connect();
            connection.startSync();

            // when
            connection.failSync();

            // then
            assertThat(connection.getSyncStatus()).isEqualTo(SyncStatus.FAILED);
            assertThat(connection.getLastSyncedAt()).isNull();
        }
    }

    @Nested
    class 연동_해제 {

        @Test
        void revoke하면_REVOKED가_되고_더이상_ACTIVE가_아니다() {
            // given
            NotionConnection connection = connect();

            // when
            connection.revoke();

            // then
            assertThat(connection.getStatus()).isEqualTo(ConnectionStatus.REVOKED);
            assertThat(connection.isActive()).isFalse();
        }
    }

    @Nested
    class 소유권_판정 {

        @Test
        void 연동한_회원이면_소유자다() {
            // given
            NotionConnection connection = connect();

            // when & then
            assertThat(connection.isOwnedBy("member-1")).isTrue();
        }

        @Test
        void 다른_회원이면_소유자가_아니다() {
            // given
            NotionConnection connection = connect();

            // when & then
            assertThat(connection.isOwnedBy("member-2")).isFalse();
        }
    }
}
