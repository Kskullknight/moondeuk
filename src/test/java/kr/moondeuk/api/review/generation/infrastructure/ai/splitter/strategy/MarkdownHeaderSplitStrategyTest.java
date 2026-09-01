package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownHeaderSplitStrategyTest {

    private final MarkdownHeaderSplitStrategy strategy = new MarkdownHeaderSplitStrategy();

    private List<String> texts(String markdown) {
        return strategy.split(markdown).stream().map(Chunk::getText).toList();
    }

    @Nested
    class 헤더_절단 {

        @Test
        void 헤더마다_새_청크로_자른다() {
            // given
            String markdown = "intro\n\n# A\nbody a\n\n## B\nbody b";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("intro", "# A\nbody a", "## B\nbody b");
        }

        @Test
        void 헤더_레벨과_무관하게_모든_헤더가_절단점이다() {
            // given
            String markdown = "# 1\n## 1-1\n### 1-1-1\n# 2";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("# 1", "## 1-1", "### 1-1-1", "# 2");
        }

        @Test
        void 서두가_없으면_첫_헤더부터_시작한다() {
            // given
            String markdown = "# A\nbody";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("# A\nbody");
        }

        @Test
        void 헤더가_없는_문서는_전체가_청크_하나다() {
            // given
            String markdown = "그냥 본문 첫 줄\n둘째 줄";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("그냥 본문 첫 줄\n둘째 줄");
        }

        @Test
        void 우물_기호만_있는_줄도_헤더다() {
            // given
            String markdown = "intro\n##\nbody";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("intro", "##\nbody");
        }

        @Test
        void 우물_기호_일곱_개는_헤더가_아니다() {
            // given
            String markdown = "####### seven\n# real";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("####### seven", "# real");
        }

        @Test
        void 우물_기호_뒤_공백이_없으면_헤더가_아니다() {
            // given
            String markdown = "#제목아님\n# real";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("#제목아님", "# real");
        }
    }

    @Nested
    class 줄바꿈_정규화 {

        @Test
        void CRLF_문서도_헤더를_인식한다() {
            // given
            String markdown = "# A\r\nbody\r\n## B\r\nb2";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("# A\nbody", "## B\nb2");
        }

        @Test
        void 단독_CR도_줄바꿈으로_정규화한다() {
            // given
            String markdown = "intro\r# A\rbody";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("intro", "# A\nbody");
        }
    }

    @Nested
    class 공백_처리 {

        @Test
        void 빈_문서는_빈_리스트를_반환한다() {
            // given
            String markdown = "";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).isEmpty();
        }

        @Test
        void 공백뿐인_문서는_빈_리스트를_반환한다() {
            // given
            String markdown = "   \n\n\t\n";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).isEmpty();
        }

        @Test
        void 공백뿐인_서두는_버린다() {
            // given
            String markdown = "\n\n# A\nbody";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("# A\nbody");
        }

        @Test
        void 섹션_끝의_빈_줄은_제거하되_마지막_줄의_끝_공백은_보존한다() {
            // given — "line1  "의 공백 2개는 마크다운 강제 줄바꿈이므로 지우면 안 된다
            String markdown = "# A\nline1  \n\n\n# B";

            // when
            List<String> texts = texts(markdown);

            // then
            assertThat(texts).containsExactly("# A\nline1  ", "# B");
        }
    }
}
