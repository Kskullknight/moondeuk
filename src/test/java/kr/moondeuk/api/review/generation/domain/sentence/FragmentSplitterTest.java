package kr.moondeuk.api.review.generation.domain.sentence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Unit;

// 개념 단위 실험의 미세 분할 — 청크를 단락·문장·청크 단위 조각으로 자른다. 조각은 개념보다 잘아야 하므로
// 헤더·짧은 조각은 이웃에 붙이고, 코드 펜스 안은 자르지 않으며, 전사 청크의 페이지 구분자는 라벨로 남긴다.
class FragmentSplitterTest {

    private static List<Fragment> split(Unit unit, int minChars, String... chunks) {
        return new FragmentSplitter(unit, minChars).split(List.of(chunks).stream().map(Chunk::of).toList());
    }

    @Test
    void 단락_단위는_빈_줄에서_자르고_조각_번호와_청크_번호를_순서대로_매긴다() {
        List<Fragment> fragments = split(Unit.PARAGRAPH, 1,
                "첫 청크 첫 단락입니다.\n\n첫 청크 둘째 단락입니다.",
                "둘째 청크 단락입니다.");

        assertThat(fragments).extracting(Fragment::text)
                .containsExactly("첫 청크 첫 단락입니다.", "첫 청크 둘째 단락입니다.", "둘째 청크 단락입니다.");
        assertThat(fragments).extracting(Fragment::index).containsExactly(0, 1, 2);
        assertThat(fragments).extracting(Fragment::chunkIndex).containsExactly(0, 0, 1);
        assertThat(fragments).extracting(Fragment::pageLabel).containsOnlyNulls();
    }

    @Test
    void 마크다운_헤더_줄은_뒤따르는_단락에_붙인다() {
        List<Fragment> fragments = split(Unit.PARAGRAPH, 1,
                "# 프로세스\n\n프로세스는 실행 중인 프로그램이다.\n\n## 상태\n\n생성·준비·실행·대기·완료가 있다.");

        assertThat(fragments).extracting(Fragment::text).containsExactly(
                "# 프로세스\n\n프로세스는 실행 중인 프로그램이다.",
                "## 상태\n\n생성·준비·실행·대기·완료가 있다.");
    }

    @Test
    void 최소_길이_미만_조각은_앞_조각에_붙이고_첫_조각이면_뒤에_붙인다() {
        List<Fragment> fragments = split(Unit.PARAGRAPH, 20,
                "짧다.\n\n이 단락은 충분히 길어서 혼자 조각이 됩니다 정말로.\n\n끝.");

        assertThat(fragments).extracting(Fragment::text).containsExactly(
                "짧다.\n\n이 단락은 충분히 길어서 혼자 조각이 됩니다 정말로.\n\n끝.");
    }

    @Test
    void 코드_펜스_안의_빈_줄에서는_자르지_않는다() {
        List<Fragment> fragments = split(Unit.PARAGRAPH, 1,
                "설명 단락입니다.\n\n```java\nint a = 1;\n\nint b = 2;\n```\n\n다음 단락입니다.");

        assertThat(fragments).extracting(Fragment::text).containsExactly(
                "설명 단락입니다.", "```java\nint a = 1;\n\nint b = 2;\n```", "다음 단락입니다.");
    }

    @Test
    void 전사_청크는_페이지_구분자로_먼저_나누고_청크_안_페이지_번호를_라벨로_남긴다() {
        List<Fragment> fragments = split(Unit.PARAGRAPH, 1,
                "<<<PAGE>>>\n1쪽 단락 하나.\n\n1쪽 단락 둘.\n\n<<<PAGE>>>\n2쪽 단락.",
                "<<<PAGE>>>\n다음 창 첫 쪽.");

        assertThat(fragments).extracting(Fragment::text)
                .containsExactly("1쪽 단락 하나.", "1쪽 단락 둘.", "2쪽 단락.", "다음 창 첫 쪽.");
        assertThat(fragments).extracting(Fragment::pageLabel).containsExactly("p1", "p1", "p2", "p1");
        assertThat(fragments).extracting(Fragment::chunkIndex).containsExactly(0, 0, 0, 1);
    }

    @Test
    void 쪽수가_붙은_구분자는_그_쪽수를_라벨로_쓴다() {
        List<Fragment> fragments = split(Unit.SENTENCE, 1,
                "<<<PAGE 12>>>\n12쪽 문장 하나. 12쪽 문장 둘.\n\n<<<PAGE 14>>>\n14쪽 문장.");

        assertThat(fragments).extracting(Fragment::text)
                .containsExactly("12쪽 문장 하나.", "12쪽 문장 둘.", "14쪽 문장.");
        assertThat(fragments).extracting(Fragment::pageLabel).containsExactly("p12", "p12", "p14");
        assertThat(FragmentSplitter.pageNumber("p14")).isEqualTo(14);
        assertThat(FragmentSplitter.pageNumber(null)).isNull();
    }

    @Test
    void 문장_단위는_단락을_문장_종결에서_더_자른다() {
        List<Fragment> fragments = split(Unit.SENTENCE, 1,
                "첫 문장이다. 둘째 문장이다! 셋째 문장인가?\n\n넷째 단락 문장.");

        assertThat(fragments).extracting(Fragment::text)
                .containsExactly("첫 문장이다.", "둘째 문장이다!", "셋째 문장인가?", "넷째 단락 문장.");
    }

    @Test
    void 청크_단위는_청크_하나가_조각_하나이고_페이지_구분자만_걷어낸다() {
        List<Fragment> fragments = split(Unit.CHUNK, 1,
                "<<<PAGE>>>\n1쪽.\n\n<<<PAGE>>>\n2쪽.", "둘째 청크\n\n단락 둘");

        assertThat(fragments).extracting(Fragment::text).containsExactly("1쪽.\n\n2쪽.", "둘째 청크\n\n단락 둘");
        assertThat(fragments).extracting(Fragment::chunkIndex).containsExactly(0, 1);
    }

    @Test
    void 공백뿐인_청크는_조각을_내지_않고_전부_공백이면_빈_목록() {
        assertThat(split(Unit.PARAGRAPH, 1, "   \n\n  ", "본문")).extracting(Fragment::text).containsExactly("본문");
        assertThat(split(Unit.PARAGRAPH, 1, "   ")).isEmpty();
    }

    @Test
    void 최소_길이는_1_이상이어야_한다() {
        assertThatThrownBy(() -> new FragmentSplitter(Unit.PARAGRAPH, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 단위_문자열_파싱은_대소문자를_무시하고_모르는_값은_거부한다() {
        assertThat(Unit.from("Paragraph")).isEqualTo(Unit.PARAGRAPH);
        assertThat(Unit.from("SENTENCE")).isEqualTo(Unit.SENTENCE);
        assertThatThrownBy(() -> Unit.from("word")).isInstanceOf(IllegalArgumentException.class);
    }
}
