package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.strategy;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MarkdownHeaderHierarchyMergeStrategyTest {

    // 기본 병합 규칙(min/max·sealed) 검증용 — 강제 병합이 결과를 오염하지 않도록 force=0으로 끈다.
    private static MarkdownHeaderHierarchyMergeStrategy strategy(int minChars, int maxChars) {
        return strategy(minChars, maxChars, 0);
    }

    private static MarkdownHeaderHierarchyMergeStrategy strategy(int minChars, int maxChars, int forceMergeChars) {
        return new MarkdownHeaderHierarchyMergeStrategy(
                new MarkdownHeaderSplitStrategy(), minChars, maxChars, forceMergeChars);
    }

    private static List<String> textsOf(List<Chunk> chunks) {
        return chunks.stream().map(Chunk::getText).toList();
    }

    @Nested
    class 파라미터_검증 {

        @Test
        void min이_0_이하면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> strategy(0, 10))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void max가_min보다_작으면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> strategy(10, 9))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 강제_병합_임계값이_음수면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> strategy(20, 60, -1))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void 강제_병합_임계값이_min보다_크면_예외가_발생한다() {
            // when & then
            assertThatThrownBy(() -> strategy(20, 60, 21))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void min과_max가_같아도_허용된다() {
            // given — 두 섹션(9자+9자)의 병합 결과가 정확히 min == max == 20
            String markdown = "# A\n가나다라마\n# B\n가나다라마";

            // when
            List<Chunk> chunks = strategy(20, 20).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# A\n가나다라마\n\n# B\n가나다라마");
        }
    }

    @Nested
    class 병합_불필요 {

        @Test
        void 모든_섹션이_min_이상이면_그대로_통과한다() {
            // given — 두 섹션 모두 min(20자) 이상
            String markdown = "# 알파\n본문이 충분히 길어서 병합되지 않는다\n## 베타\n둘째 본문도 충분히 길어서 병합되지 않는다";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly(
                    "# 알파\n본문이 충분히 길어서 병합되지 않는다",
                    "## 베타\n둘째 본문도 충분히 길어서 병합되지 않는다");
        }

        @Test
        void 빈_문서는_빈_리스트를_반환한다() {
            // when
            List<Chunk> chunks = strategy(20, 60).split("");

            // then
            assertThat(chunks).isEmpty();
        }

        @Test
        void 헤더가_없는_문서는_전체가_한_chunk다() {
            // when
            List<Chunk> chunks = strategy(20, 60).split("그냥 본문");

            // then
            assertThat(textsOf(chunks)).containsExactly("그냥 본문");
        }

        @Test
        void max를_초과하는_단일_섹션도_그대로_통과한다() {
            // given — max(60자)를 넘는 단일 섹션: 크기 기반 분할이 없다는 계약을 고정한다
            String markdown = "# 제목\n" + "가".repeat(70);

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# 제목\n" + "가".repeat(70));
        }
    }

    @Nested
    class 형제_병합 {

        @Test
        void 자잘한_형제_섹션들을_빈_줄_하나로_이어_병합한다() {
            // given — 두 형제 섹션 모두 min(20자) 미만
            String markdown = "# A\na\n# B\nb";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# A\na\n\n# B\nb");
        }

        @Test
        void min_이상인_형제끼리는_병합하지_않는다() {
            // given — 두 형제 섹션 모두 min(20자) 이상
            String markdown = "# 감마\n셋째 본문도 충분히 길어서 병합되지 않는다\n# 델타\n넷째 본문도 충분히 길어서 병합되지 않는다";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly(
                    "# 감마\n셋째 본문도 충분히 길어서 병합되지 않는다",
                    "# 델타\n넷째 본문도 충분히 길어서 병합되지 않는다");
        }

        @Test
        void 자잘한_마지막_형제는_앞_형제에_붙는다() {
            // given — 앞 형제는 min 이상(25자), 마지막 형제만 자잘함(5자)
            String markdown = "# 알파\n본문이 충분히 길어서 병합되지 않는다\n# B\nb";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# 알파\n본문이 충분히 길어서 병합되지 않는다\n\n# B\nb");
        }

        @Test
        void 합계가_정확히_max면_병합한다() {
            // given — 10자 + 구분자 2자 + 48자 = 정확히 max(60자)
            String markdown = "# A\n가나다라마바\n# B\n" + "나".repeat(44);

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# A\n가나다라마바\n\n# B\n" + "나".repeat(44));
            assertThat(chunks.get(0).getText()).hasSize(60);
        }

        @Test
        void 합계가_max를_1자_넘으면_병합하지_않는다() {
            // given — 10자 + 구분자 2자 + 49자 = max + 1(61자)
            String markdown = "# A\n가나다라마바\n# B\n" + "나".repeat(45);

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly(
                    "# A\n가나다라마바",
                    "# B\n" + "나".repeat(45));
        }
    }

    @Nested
    class 서브트리_붕괴 {

        @Test
        void 자잘한_하위_섹션들은_부모와_함께_한_chunk로_붕괴한다() {
            // given — 부모(6자)와 하위 섹션들(각 6자) 전부 자잘함
            String markdown = "# A\n본문\n## B\nb\n## C\nc";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# A\n본문\n\n## B\nb\n\n## C\nc");
        }

        @Test
        void 본문_없는_부모_헤더는_첫_자식과_병합된다() {
            // given — 부모는 헤더뿐(4자), 자식은 min 이상(27자)
            String markdown = "# 제목\n## 소제목\n하위 본문이 충분히 길어서 그대로 남는다";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# 제목\n\n## 소제목\n하위 본문이 충분히 길어서 그대로 남는다");
        }

        @Test
        void 서브트리가_max를_넘으면_부분_병합한다() {
            // given — 부모(5자)+첫 자식(49자)=56자까지만 max(60자) 이내, 둘째 자식(6자)은 넘침
            String markdown = "# A\na\n## B\n" + "다".repeat(44) + "\n## C\nc";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly(
                    "# A\na\n\n## B\n" + "다".repeat(44),
                    "## C\nc");
        }

        @Test
        void 여러_조각으로_남은_서브트리의_꼬리는_다음_형제와_병합하지_않는다() {
            // given — # A 서브트리는 두 조각으로 남고, 꼬리(## A2)와 다음 형제(# B)는 둘 다 자잘함
            String markdown = "# A\na\n## A1\n" + "라".repeat(44) + "\n## A2\nx\n# B\nb";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then — 꼬리 조각은 봉인되어 # B와 붙지 않는다
            assertThat(textsOf(chunks)).containsExactly(
                    "# A\na\n\n## A1\n" + "라".repeat(44),
                    "## A2\nx",
                    "# B\nb");
        }

        @Test
        void 붕괴된_서브트리는_상위_레벨에서_다시_병합_후보가_된다() {
            // given — # A 서브트리(14자로 붕괴)가 루트 레벨에서 # B(5자)와 다시 병합된다
            String markdown = "# A\na\n## A1\nx\n# B\nb";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# A\na\n\n## A1\nx\n\n# B\nb");
        }
    }

    @Nested
    class 강제_병합 {

        // 픽스처: # A 서브트리가 [57자, "## A2\nx"(7자)] 두 조각으로 남고(봉인), # B는 12자.
        private static final String SEALED_TAIL_DOC =
                "# A\na\n## A1\n" + "라".repeat(44) + "\n## A2\nx\n# B\n가나다라마바사아";

        @Test
        void 임계값_미만_꼬리는_max를_넘어도_앞_조각에_병합된다() {
            // given — 강제 병합이 없으면 [57(봉인), 7(봉인), 12] 세 조각. 7자 꼬리는 임계값(10) 미만.
            // when
            List<Chunk> chunks = strategy(20, 60, 10).split(SEALED_TAIL_DOC);

            // then — 자기 레벨(# A)에서 앞 조각에 흡수되고(66자 > max 60도 허용), 12자 # B는 그대로.
            assertThat(textsOf(chunks)).containsExactly(
                    "# A\na\n\n## A1\n" + "라".repeat(44) + "\n\n## A2\nx",
                    "# B\n가나다라마바사아");
            assertThat(chunks.get(0).getText()).hasSize(66);
        }

        @Test
        void 임계값_미만_부모_헤더는_봉인된_자식_조각에_병합되고_봉인은_유지된다() {
            // given — ## C 서브트리가 [51, 12] 두 조각으로 봉인되어 올라오고, 부모 # P는 5자(임계값 미만)
            String markdown = "# P\np\n## C\n" + "다".repeat(46) + "\n### D\n가나다라마바";

            // when
            List<Chunk> chunks = strategy(20, 60, 10).split(markdown);

            // then — 부모 헤더는 봉인된 첫 조각에 흡수되되, 그 결과가 뒤 조각(### D)까지 끌어들이지는 않는다
            assertThat(textsOf(chunks)).containsExactly(
                    "# P\np\n\n## C\n" + "다".repeat(46),
                    "### D\n가나다라마바");
        }

        @Test
        void 첫_조각이_임계값_미만이면_다음_조각에_병합된다() {
            // given — 서두(2자)와 58자 섹션: 일반 병합은 합계 62 > max(60)라 불가
            String markdown = "서두\n# A\n" + "가".repeat(54);

            // when
            List<Chunk> chunks = strategy(20, 60, 10).split(markdown);

            // then — 앞 조각이 없으므로 다음 조각으로 흡수된다 (max 무시)
            assertThat(textsOf(chunks)).containsExactly("서두\n\n# A\n" + "가".repeat(54));
        }

        @Test
        void 임계값과_같은_크기는_강제_병합하지_않는다() {
            // given — 꼬리 조각이 정확히 임계값(10자)인 문서
            String markdown = "# A\na\n## A1\n" + "라".repeat(44) + "\n## A2\n가나다라\n# B\n가나다라마바사아";

            // when
            List<Chunk> chunks = strategy(20, 60, 10).split(markdown);

            // then — 강제 병합은 임계값 '미만'에만 적용된다
            assertThat(textsOf(chunks)).containsExactly(
                    "# A\na\n\n## A1\n" + "라".repeat(44),
                    "## A2\n가나다라",
                    "# B\n가나다라마바사아");
        }

        @Test
        void 임계값_0은_강제_병합을_끈다() {
            // when
            List<Chunk> chunks = strategy(20, 60, 0).split(SEALED_TAIL_DOC);

            // then — 봉인 규칙이 그대로 유지된다
            assertThat(textsOf(chunks)).containsExactly(
                    "# A\na\n\n## A1\n" + "라".repeat(44),
                    "## A2\nx",
                    "# B\n가나다라마바사아");
        }
    }

    @Nested
    class 계층_구조 {

        @Test
        void 레벨을_건너뛴_헤더는_가장_가까운_상위_헤더의_자식이다() {
            // given — h1 → h3 건너뜀: 자잘한 h3(7자)는 h1(25자)의 자식으로 흡수되고, 다음 h1과는 붙지 않는다
            String markdown = "# 알파\n본문이 충분히 길어서 병합되지 않는다\n### C\nc\n# 베타\n둘째 본문도 충분히 길어서 병합되지 않는다";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly(
                    "# 알파\n본문이 충분히 길어서 병합되지 않는다\n\n### C\nc",
                    "# 베타\n둘째 본문도 충분히 길어서 병합되지 않는다");
        }

        @Test
        void 레벨_6_헤더까지_계층으로_인식한다() {
            // given — h1~h6 사슬, 전부 자잘함(합계 55자 ≤ max 60자)
            String markdown = "# a\nx\n## b\nx\n### c\nx\n#### d\nx\n##### e\nx\n###### f\nx";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly(
                    "# a\nx\n\n## b\nx\n\n### c\nx\n\n#### d\nx\n\n##### e\nx\n\n###### f\nx");
        }

        @Test
        void 헤더_없는_서두는_최상위_형제로서_병합된다() {
            // given — 서두(5자)와 첫 헤더 섹션(5자)은 루트 레벨의 형제
            String markdown = "서두 본문\n# A\na";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("서두 본문\n\n# A\na");
        }

        @Test
        void 자잘한_최상위_섹션_서브트리끼리도_병합된다() {
            // given — 서로 다른 # 서브트리라도 완결(붕괴)된 뒤에는 루트 레벨에서 병합된다는 계약을 고정한다
            String markdown = "# A\n짧음\n## A-1\n짧음\n# B\n짧음";

            // when
            List<Chunk> chunks = strategy(20, 60).split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# A\n짧음\n\n## A-1\n짧음\n\n# B\n짧음");
        }
    }

    @Nested
    class 섹션_상한_분할과의_조합 {

        @Test
        void 상한_분할된_형제_조각은_max를_넘어_병합되지_않는다() {
            // given — 상한 40으로 잘린 조각 2개(각 ~36자)는 헤더가 같은 형제. min(1) 이상이라 병합 후보도 아니고,
            // 합치면 max(40)를 넘으므로 그대로 남아야 한다
            String markdown = "# 제목\n" + "가".repeat(30) + "\n\n" + "나".repeat(30);
            MarkdownHeaderHierarchyMergeStrategy strategy = new MarkdownHeaderHierarchyMergeStrategy(
                    new MarkdownSectionCapStrategy(new MarkdownHeaderSplitStrategy(), 40), 1, 40, 0);

            // when
            List<Chunk> chunks = strategy.split(markdown);

            // then
            assertThat(textsOf(chunks)).containsExactly("# 제목\n" + "가".repeat(30), "# 제목\n" + "나".repeat(30));
        }
    }
}
