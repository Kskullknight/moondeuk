package kr.moondeuk.api.review.generation.domain.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

// 단어장 청크 결정적 파싱(DEV-658) — LLM 없이 "단어 | 뜻" 표 행과 "단어 — 뜻" 줄을 항목으로 뽑는다.
// 실측 형식(교육부지정 필수영단어 3000 전사본): "| 2 | abandon | 버리다 |", 헤더 "| 번호 | 단어 | 뜻 |", 구분선 "|---:|---|---|".
class VocabParserTest {

    @Test
    void 번호_단어_뜻_표_행에서_단어와_뜻을_뽑는다() {
        List<VocabEntry> entries = VocabParser.parse("""
                | 2 | abandon | 버리다 |
                | 3 | able | 할 수 있는 |
                """);

        assertThat(entries).extracting(VocabEntry::term).containsExactly("abandon", "able");
        assertThat(entries).extracting(VocabEntry::meaning).containsExactly("버리다", "할 수 있는");
    }

    @Test
    void 번호_열이_없는_단어_뜻_표_행도_뽑는다() {
        List<VocabEntry> entries = VocabParser.parse("""
                | abandon | 버리다 |
                | absent | 부재의 |
                """);

        assertThat(entries).extracting(VocabEntry::term).containsExactly("abandon", "absent");
        assertThat(entries).extracting(VocabEntry::meaning).containsExactly("버리다", "부재의");
    }

    @Test
    void 표_헤더와_구분선은_항목으로_세지_않는다() {
        List<VocabEntry> entries = VocabParser.parse("""
                | No.
                | 영단어 | 뜻 |
                | 번호 | 단어 | 뜻 |
                |---:|---|---|
                | 1 | a | 하나의 |
                """);

        assertThat(entries).extracting(VocabEntry::term).containsExactly("a");
    }

    @Test
    void 단어_대시_뜻_줄을_뽑는다() {
        List<VocabEntry> entries = VocabParser.parse("""
                abandon — 버리다
                absent - 부재의
                absorb : 흡수하다
                abstract\t추상적인
                """);

        assertThat(entries).extracting(VocabEntry::term)
                .containsExactly("abandon", "absent", "absorb", "abstract");
        assertThat(entries).extracting(VocabEntry::meaning)
                .containsExactly("버리다", "부재의", "흡수하다", "추상적인");
    }

    @Test
    void 뜻에_쉼표가_있어도_한_항목으로_뽑는다() {
        List<VocabEntry> entries = VocabParser.parse("| 2030 | portion | 일부, 부분 |");

        assertThat(entries).singleElement().satisfies(entry -> {
            assertThat(entry.term()).isEqualTo("portion");
            assertThat(entry.meaning()).isEqualTo("일부, 부분");
        });
    }

    @Test
    void 줄이_잘린_행은_버린다() {
        // 청크 경계에서 표 행이 둘로 갈린 실측 사례 — 앞 청크 끝 "| 110 | A.M.", 다음 청크 첫 줄 "| 오전 |"
        assertThat(VocabParser.parse("| 110 | A.M.")).isEmpty();
        assertThat(VocabParser.parse("| 오전 |")).isEmpty();
        // 닫는 | 없이 끊긴 행 — 셀이 둘 남아도 마지막 셀이 잘렸을 수 있어 버린다
        assertThat(VocabParser.parse("| 2699 | theater | 극장")).isEmpty();
    }

    @Test
    void 뜻이_비었거나_글자가_없으면_버린다() {
        List<VocabEntry> entries = VocabParser.parse("""
                | 2699 | theater | #ERROR! |
                | 2700 | theme |  |
                | 2701 | then | 그때 |
                """);

        assertThat(entries).extracting(VocabEntry::term).containsExactly("then");
    }

    @Test
    void 항목마다_원문_행을_근거로_남긴다() {
        List<VocabEntry> entries = VocabParser.parse("""
                | 2 | abandon | 버리다 |
                absent — 부재의
                """);

        assertThat(entries).extracting(VocabEntry::evidence)
                .containsExactly("| 2 | abandon | 버리다 |", "absent — 부재의");
    }

    @Test
    void 설명문_줄은_항목으로_뽑지_않는다() {
        List<VocabEntry> entries = VocabParser.parse("""
                이 단어장은 교육부 지정 필수 영단어 3000개를 알파벳 순으로 정리했다.
                각 단어는 대표 뜻 하나만 실었다 - 자세한 용례는 사전을 참고한다.
                | 2 | abandon | 버리다 |
                """);

        assertThat(entries).extracting(VocabEntry::term).containsExactly("abandon");
    }

    // 뜻 칸에 섞인 품사 표시(실측: 2,997행 중 24행) — 문항 "뜻이 '...'인 단어는?" 에 그대로 드러나지 않게 지운다
    private static String meaningOf(String row) {
        return VocabParser.parse(row).get(0).meaning();
    }

    @Test
    void 뜻_앞의_영문_품사_약어를_지운다() {
        assertThat(meaningOf("| 2970 | within | prop.-의 안쪽에 안으로 내부 |")).isEqualTo("-의 안쪽에 안으로 내부");
        assertThat(meaningOf("| 2698 | the | art.저 |")).isEqualTo("저");
        assertThat(meaningOf("| 2941 | whereas | cnj.(-인)까닭에 |")).isEqualTo("(-인)까닭에");
        assertThat(meaningOf("| 37 | act | vi 행동하다 |")).isEqualTo("행동하다");
        assertThat(meaningOf("| 1826 | notion | n,관념 |")).isEqualTo("관념");
        assertThat(meaningOf("| 402 | can | au-할 수 있다 |")).isEqualTo("-할 수 있다");
        assertThat(meaningOf("| 728 | dare | au 감히 -하다 |")).isEqualTo("감히 -하다");
        assertThat(meaningOf("| 655 | could | aucan 의 과거 |")).isEqualTo("can 의 과거");
    }

    @Test
    void 뜻_중간의_품사_약어도_지운다() {
        assertThat(meaningOf("| 2940 | where | 어디에 (-하는)곳에 pr.어디 (문제의)장소 |"))
                .isEqualTo("어디에 (-하는)곳에 어디 (문제의)장소");
    }

    @Test
    void 뜻_앞의_한글_품사_표시를_지운다() {
        assertThat(meaningOf("abandon — [동] 버리다")).isEqualTo("버리다");
        assertThat(meaningOf("| apple | (명) 사과 |")).isEqualTo("사과");
    }

    @Test
    void 괄호_안_영단어_동의어는_남긴다() {
        assertThat(meaningOf("| 414 | capture | 붙잡다(=catch) |")).isEqualTo("붙잡다(=catch)");
        assertThat(meaningOf("| 300 | bit | bite 의 과거(분사) 작은 조각 |")).isEqualTo("bite 의 과거(분사) 작은 조각");
        assertThat(meaningOf("| 1279 | grief | 심한 슬픔(deep sorrow) |")).isEqualTo("심한 슬픔(deep sorrow)");
    }

    @Test
    void 영영_뜻의_첫_단어는_품사_약어로_보지_않는다() {
        assertThat(meaningOf("| apple | a round fruit |")).isEqualTo("a round fruit");
        assertThat(meaningOf("| vivid | vi brightly coloured |")).isEqualTo("vi brightly coloured");
    }

    @Test
    void 품사_약어를_지워_뜻이_비면_항목을_버린다() {
        assertThat(VocabParser.parse("| 9 | pencil | n. |")).isEmpty();
    }

    @Test
    void 근거는_정제_전_원문_행_그대로다() {
        assertThat(VocabParser.parse("| 2698 | the | art.저 |")).singleElement()
                .satisfies(entry -> assertThat(entry.evidence()).isEqualTo("| 2698 | the | art.저 |"));
    }
}
