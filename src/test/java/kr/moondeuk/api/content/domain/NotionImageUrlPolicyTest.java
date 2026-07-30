package kr.moondeuk.api.content.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotionImageUrlPolicyTest {

    @Nested
    class 노션_호스팅_판정 {

        @Test
        void virtual_hosted_스타일_노션_S3는_노션_호스팅이다() {
            // when & then — 실측 표본이 이 형태
            assertThat(NotionImageUrlPolicy.isNotionHosted(
                    "https://prod-files-secure.s3.us-west-2.amazonaws.com/ws/block/img.png?X-Amz-Expires=3600"))
                    .isTrue();
        }

        @Test
        void path_style_노션_S3는_노션_호스팅이다() {
            // when & then
            assertThat(NotionImageUrlPolicy.isNotionHosted(
                    "https://s3.us-west-2.amazonaws.com/secure.notion-static.com/uuid/img.png"))
                    .isTrue();
        }

        @Test
        void notion_static과_notion_so_서브도메인은_노션_호스팅이다() {
            // when & then
            assertThat(NotionImageUrlPolicy.isNotionHosted("https://img.notion-static.com/a.png")).isTrue();
            assertThat(NotionImageUrlPolicy.isNotionHosted("https://file.notion.so/f/token")).isTrue();
        }

        @Test
        void 외부_호스트는_노션_호스팅이_아니다() {
            // when & then
            assertThat(NotionImageUrlPolicy.isNotionHosted("https://example.com/photo.png")).isFalse();
        }

        @Test
        void 경로에_노션_호스트명을_위장해도_속지_않는다() {
            // when & then — host가 아니라 path에 들어간 호스트명은 판정에 쓰지 않는다
            assertThat(NotionImageUrlPolicy.isNotionHosted(
                    "https://evil.com/prod-files-secure.s3.us-west-2.amazonaws.com/img.png")).isFalse();
            assertThat(NotionImageUrlPolicy.isNotionHosted(
                    "https://s3.us-west-2.amazonaws.com/evil-bucket/secure.notion-static.com/img.png")).isFalse();
        }

        @Test
        void 호스트명_끝부분만_비슷한_도메인은_노션_호스팅이_아니다() {
            // when & then — endsWith는 점 경계까지 포함해 검사한다
            assertThat(NotionImageUrlPolicy.isNotionHosted("https://fakenotion.so/a.png")).isFalse();
            assertThat(NotionImageUrlPolicy.isNotionHosted("https://evilnotion-static.com/a.png")).isFalse();
        }

        @Test
        void https가_아니면_노션_호스팅이_아니다() {
            // when & then
            assertThat(NotionImageUrlPolicy.isNotionHosted("http://prod-files-secure.s3.us-west-2.amazonaws.com/a.png"))
                    .isFalse();
        }

        @Test
        void URL이_아니면_노션_호스팅이_아니다() {
            // when & then
            assertThat(NotionImageUrlPolicy.isNotionHosted("총 매출은 $100 (전년 대비)")).isFalse();
        }
    }
}
