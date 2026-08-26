package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MarkdownSectionCapStrategyTest {

    private static MarkdownSectionCapStrategy strategy(int maxChars) {
        return new MarkdownSectionCapStrategy(new MarkdownHeaderSplitStrategy(), maxChars);
    }

    private static List<String> textsOf(List<Chunk> chunks) {
        return chunks.stream().map(Chunk::getText).toList();
    }

    private static String repeat(String unit, int times) {
        return unit.repeat(times);
    }

    @Nested
    class 파라미터_검증 {

        @Test
        void 상한이_0_이하면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> strategy(0))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 상한_이하 {

        @Test
        void 상한_이하_섹션은_그대로_통과한다() {
            // given
            String text = "# 제목\n본문 한 줄\n\n## 소제목\n둘째 본문";

            // when
            List<Chunk> chunks = strategy(100).split(text);

            // then
            assertThat(textsOf(chunks)).containsExactly("# 제목\n본문 한 줄", "## 소제목\n둘째 본문");
        }
    }

    @Nested
    class 상한_초과 {

        @Test
        void 상한_초과_섹션은_문단_경계에서_나뉜다() {
            // given — 헤더 5자 + 문단 3개(각 20자). 상한 50이면 한 조각에 문단 2개까지 못 들어간다(5+1+20+2+20=48 ≤ 50이라 들어감)
            String p1 = repeat("가", 20);
            String p2 = repeat("나", 20);
            String p3 = repeat("다", 20);
            String text = "# 제목\n" + p1 + "\n\n" + p2 + "\n\n" + p3;

            // when
            List<Chunk> chunks = strategy(50).split(text);

            // then — 문단 중간에서 잘리지 않는다
            assertThat(textsOf(chunks)).allSatisfy(piece -> {
                assertThat(piece).doesNotContain("가나").doesNotContain("나다");
                assertThat(piece.length()).isLessThanOrEqualTo(50);
            });
            assertThat(String.join("", textsOf(chunks)))
                    .contains(p1).contains(p2).contains(p3);
        }

        @Test
        void 이어지는_조각은_원래_헤더_줄로_시작한다() {
            // given
            String text = "## 소제목\n" + repeat("가", 30) + "\n\n" + repeat("나", 30);

            // when
            List<Chunk> chunks = strategy(45).split(text);

            // then
            assertThat(chunks).hasSize(2);
            assertThat(textsOf(chunks)).allSatisfy(piece -> assertThat(piece).startsWith("## 소제목\n"));
        }

        @Test
        void 헤더_없는_프리앰블도_상한으로_나뉜다() {
            // given
            String text = repeat("가", 30) + "\n\n" + repeat("나", 30);

            // when
            List<Chunk> chunks = strategy(40).split(text);

            // then
            assertThat(textsOf(chunks)).containsExactly(repeat("가", 30), repeat("나", 30));
        }

        @Test
        void 문단이_너무_길면_줄_경계로_내려간다() {
            // given — 문단 하나가 줄 3개(각 20자)로 상한 45를 넘는다
            String text = "# 제목\n" + repeat("가", 20) + "\n" + repeat("나", 20) + "\n" + repeat("다", 20);

            // when
            List<Chunk> chunks = strategy(45).split(text);

            // then
            assertThat(chunks).hasSizeGreaterThan(1);
            assertThat(textsOf(chunks)).allSatisfy(piece -> {
                assertThat(piece.length()).isLessThanOrEqualTo(45);
                assertThat(piece).doesNotContain("가나").doesNotContain("나다");
            });
        }

        @Test
        void 줄이_너무_길면_문장_경계로_내려간다() {
            // given — 한 줄에 문장 3개
            String s1 = repeat("가", 15) + ".";
            String s2 = repeat("나", 15) + ".";
            String s3 = repeat("다", 15) + ".";
            String text = "# 제목\n" + s1 + " " + s2 + " " + s3;

            // when
            List<Chunk> chunks = strategy(45).split(text);

            // then
            assertThat(chunks).hasSizeGreaterThan(1);
            assertThat(textsOf(chunks)).allSatisfy(piece -> {
                assertThat(piece.length()).isLessThanOrEqualTo(45);
                assertThat(piece).doesNotContain("가나").doesNotContain("나다");
            });
        }

        @Test
        void 문장도_없으면_강제로_자른다() {
            // given — 경계가 전혀 없는 긴 토큰
            String text = "# 제목\n" + repeat("가", 100);

            // when
            List<Chunk> chunks = strategy(40).split(text);

            // then
            assertThat(textsOf(chunks)).allSatisfy(piece -> assertThat(piece.length()).isLessThanOrEqualTo(40));
            assertThat(String.join("", textsOf(chunks)).replace("# 제목\n", "")).isEqualTo(repeat("가", 100));
        }

        @Test
        void 조각_크기는_균등하게_배분되어_꼬리_파편이_없다() {
            // given — 문단 10개(각 10자). 상한 55면 그리디는 5+5+... 마지막에 파편이 남지만 균등 배분이면 5:5로 나뉜다
            StringBuilder sb = new StringBuilder("# 제목");
            for (int i = 0; i < 10; i++) {
                sb.append("\n\n").append(repeat(Character.toString((char) ('a' + i)), 10));
            }

            // when
            List<Chunk> chunks = strategy(70).split(sb.toString());

            // then — 총 본문 118자(문단 10×10 + 구분자 9×2) / 예산 63 → 2조각, 각각 문단 5개
            assertThat(chunks).hasSize(2);
            assertThat(chunks.get(0).getText().chars().filter(c -> c == '\n').count())
                    .isEqualTo(chunks.get(1).getText().chars().filter(c -> c == '\n').count());
        }
    }

    @Nested
    class 코드_펜스 {

        @Test
        void 코드_펜스_안에서는_절대_자르지_않는다() {
            // given — 펜스 블록 안에 빈 줄이 있어도 문단 경계로 취급하지 않는다
            String fence = "```java\n" + repeat("x", 10) + "\n\n" + repeat("y", 10) + "\n```";
            String text = "# 제목\n" + repeat("가", 20) + "\n\n" + fence + "\n\n" + repeat("나", 20);

            // when
            List<Chunk> chunks = strategy(45).split(text);

            // then
            assertThat(textsOf(chunks)).anySatisfy(piece -> assertThat(piece).contains(fence));
        }

        @Test
        void 펜스_블록이_상한보다_크면_홀로_초과_방출된다() {
            // given
            String fence = "```\n" + repeat("x", 60) + "\n```";
            String text = "# 제목\n" + repeat("가", 20) + "\n\n" + fence + "\n\n" + repeat("나", 20);

            // when
            List<Chunk> chunks = strategy(45).split(text);

            // then
            assertThat(textsOf(chunks)).contains("# 제목\n" + fence);
        }
    }
}
