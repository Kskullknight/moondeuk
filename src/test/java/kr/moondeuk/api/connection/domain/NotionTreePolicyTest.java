package kr.moondeuk.api.connection.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotionTreePolicyTest {

    NotionTreePolicy policy = new NotionTreePolicy();

    @Nested
    class 페이지_배치 {

        @Test
        void 워크스페이스_직속_페이지는_1계층이다() {
            // given
            NotionParent parent = new NotionParent("workspace", null, null);

            // when
            var placement = policy.placePage(parent);

            // then
            assertThat(placement).isPresent();
            assertThat(placement.get().parentId()).isNull();
        }

        @Test
        void 페이지_부모를_가지면_그_페이지의_자식이다() {
            // given
            NotionParent parent = new NotionParent("page_id", "root-1", null);

            // when & then
            assertThat(policy.placePage(parent)).map(NotionTreePolicy.Placement::parentId)
                    .contains("root-1");
        }

        @Test
        void 행_페이지는_소속_데이터베이스의_자식이다() {
            // given - data_source_id parent에는 database_id가 함께 온다
            NotionParent parent = new NotionParent("data_source_id", null, "db-1");

            // when & then
            assertThat(policy.placePage(parent)).map(NotionTreePolicy.Placement::parentId)
                    .contains("db-1");
        }

        @Test
        void 레거시_database_id_부모도_해당_데이터베이스의_자식으로_본다() {
            // given - 2025-09-03 이전 형태로 와도 행 페이지를 잃으면 안 된다
            NotionParent parent = new NotionParent("database_id", null, "db-1");

            // when & then
            assertThat(policy.placePage(parent)).map(NotionTreePolicy.Placement::parentId)
                    .contains("db-1");
        }

        @Test
        void 블록에_중첩된_페이지는_목록에서_뺀다() {
            // given - 토글·컬럼 안에 만든 페이지는 parent가 block_id로 온다
            NotionParent parent = new NotionParent("block_id", null, null);

            // when & then
            assertThat(policy.placePage(parent)).isEmpty();
        }

        @Test
        void 알_수_없는_부모_타입의_페이지는_목록에서_뺀다() {
            // given - agent_id 등 앞으로 늘어날 타입이 루트로 승격되면 안 된다
            NotionParent parent = new NotionParent("agent_id", null, null);

            // when & then
            assertThat(policy.placePage(parent)).isEmpty();
        }
    }

    @Nested
    class 데이터베이스_배치 {

        @Test
        void 워크스페이스_직속_데이터베이스는_1계층이다() {
            // given
            NotionParent parent = new NotionParent("workspace", null, null);

            // when
            var placement = policy.placeDatabase(parent);

            // then - 제외(Optional.empty)와 구분되어야 하므로 존재 여부를 먼저 확인한다
            assertThat(placement).isPresent();
            assertThat(placement.get().parentId()).isNull();
        }

        @Test
        void 페이지_아래_데이터베이스는_그_페이지의_자식이다() {
            // given
            NotionParent parent = new NotionParent("page_id", "root-1", null);

            // when & then
            assertThat(policy.placeDatabase(parent)).map(NotionTreePolicy.Placement::parentId)
                    .contains("root-1");
        }

        @Test
        void 블록에_중첩된_데이터베이스는_목록에서_뺀다() {
            // given
            NotionParent parent = new NotionParent("block_id", null, null);

            // when & then
            assertThat(policy.placeDatabase(parent)).isEmpty();
        }
    }

    @Nested
    class 휴지통과_보관 {

        @Test
        void 휴지통이거나_보관된_항목은_제외한다() {
            // when & then
            assertThat(policy.isDiscarded(true, false)).isTrue();
            assertThat(policy.isDiscarded(false, true)).isTrue();
        }

        @Test
        void 둘_다_아니면_제외하지_않는다() {
            // when & then
            assertThat(policy.isDiscarded(false, false)).isFalse();
        }
    }
}
