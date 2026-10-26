package kr.moondeuk.api.review.generation.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FolderNamingPolicyTest {

    FolderNamingPolicy policy = new FolderNamingPolicy(255, "제목 없음");

    @Nested
    class 파일명_유래_이름 {

        @Test
        void 마지막_확장자를_제거한다() {
            // when & then
            assertThat(policy.fromFileName("note.pdf")).isEqualTo("note");
            assertThat(policy.fromFileName("공부 노트.md")).isEqualTo("공부 노트");
        }

        @Test
        void 대문자_확장자도_제거한다() {
            // when & then
            assertThat(policy.fromFileName("NOTE.PDF")).isEqualTo("NOTE");
        }

        @Test
        void 점이_여러_개면_마지막_확장자만_제거한다() {
            // when & then
            assertThat(policy.fromFileName("1주차.정리본.pdf")).isEqualTo("1주차.정리본");
        }

        @Test
        void 어떤_확장자든_화이트리스트_없이_제거한다() {
            // when & then
            assertThat(policy.fromFileName("report.zip")).isEqualTo("report");
        }

        @Test
        void 점이_없는_이름은_그대로_둔다() {
            // when & then
            assertThat(policy.fromFileName("점없는이름")).isEqualTo("점없는이름");
        }

        @Test
        void 확장자만_있는_파일명은_기본_이름으로_대체한다() {
            // when & then
            assertThat(policy.fromFileName(".pdf")).isEqualTo("제목 없음");
        }

        @Test
        void 비거나_공백뿐이면_기본_이름으로_대체한다() {
            // when & then
            assertThat(policy.fromFileName("")).isEqualTo("제목 없음");
            assertThat(policy.fromFileName("   ")).isEqualTo("제목 없음");
            assertThat(policy.fromFileName(null)).isEqualTo("제목 없음");
        }

        @Test
        void 앞뒤_공백을_제거한다() {
            // when & then
            assertThat(policy.fromFileName("  note.pdf  ")).isEqualTo("note");
        }

        @Test
        void 상한을_넘으면_잘라낸다() {
            // given
            String longName = "가".repeat(300) + ".pdf";

            // when
            String result = policy.fromFileName(longName);

            // then
            assertThat(result).hasSize(255);
            assertThat(result).isEqualTo("가".repeat(255));
        }
    }

    @Nested
    class 노션_제목_유래_이름 {

        @Test
        void 확장자를_제거하지_않는다() {
            // when & then
            assertThat(policy.fromNotionTitle("회의록.pdf")).isEqualTo("회의록.pdf");
        }

        @Test
        void 앞뒤_공백을_제거한다() {
            // when & then
            assertThat(policy.fromNotionTitle("  회의록  ")).isEqualTo("회의록");
        }

        @Test
        void 빈_제목이면_기본_이름으로_대체한다() {
            // when & then
            assertThat(policy.fromNotionTitle("")).isEqualTo("제목 없음");
            assertThat(policy.fromNotionTitle("   ")).isEqualTo("제목 없음");
            assertThat(policy.fromNotionTitle(null)).isEqualTo("제목 없음");
        }

        @Test
        void 상한을_넘으면_잘라낸다() {
            // when & then
            assertThat(policy.fromNotionTitle("나".repeat(300))).isEqualTo("나".repeat(255));
        }
    }

    @Nested
    class 사용자_지정_이름 {

        @Test
        void 확장자를_제거하지_않고_공백만_다듬는다() {
            // when & then
            assertThat(policy.fromUserInput("  내 폴더.pdf  ")).isEqualTo("내 폴더.pdf");
        }

        @Test
        void 상한을_넘으면_조용히_잘라낸다() {
            // when & then
            assertThat(policy.fromUserInput("다".repeat(300))).isEqualTo("다".repeat(255));
        }
    }

    // macOS 파일명은 자모 분리형(NFD)으로 올라온다 — 폴더명은 완성형(NFC)으로 고정한다(DEV-674)
    @Nested
    class 유니코드_정규화 {

        private static final String NFD_RYUSEONG = "\u1105\u1172\u1109\u1165\u11BC";
        private static final String NFC_RYUSEONG = "\uB958\uC131";

        @Test
        void 파일명_유래_이름은_NFC로_정규화된다() {
            // when & then
            assertThat(policy.fromFileName(NFD_RYUSEONG + ".pdf")).isEqualTo(NFC_RYUSEONG);
        }

        @Test
        void 노션_제목_유래_이름은_NFC로_정규화된다() {
            // when & then
            assertThat(policy.fromNotionTitle(NFD_RYUSEONG)).isEqualTo(NFC_RYUSEONG);
        }

        @Test
        void 사용자_지정_이름은_NFC로_정규화된다() {
            // when & then
            assertThat(policy.fromUserInput("  " + NFD_RYUSEONG + "  ")).isEqualTo(NFC_RYUSEONG);
        }

        @Test
        void 상한은_NFC_길이_기준으로_잰다() {
            // given — NFD "가"(2유닛) 255개는 510유닛이지만 NFC 로는 255유닛이라 잘리면 안 된다
            String nfdGa = "\u1100\u1161";

            // when & then
            assertThat(policy.fromNotionTitle(nfdGa.repeat(255))).isEqualTo("가".repeat(255));
            assertThat(policy.fromNotionTitle(nfdGa.repeat(256))).isEqualTo("가".repeat(255));
        }
    }

    @Nested
    class 여러_파일_이름_조합 {

        @Test
        void 나머지가_없으면_첫_이름만_쓴다() {
            // when & then
            assertThat(policy.compose("note", 0)).isEqualTo("note");
        }

        @Test
        void 나머지가_있으면_외_N개를_붙인다() {
            // when & then
            assertThat(policy.compose("note", 2)).isEqualTo("note 외 2개");
        }

        @Test
        void 상한을_넘으면_첫_이름을_줄여_접미사를_보존한다() {
            // given
            String longFirst = "라".repeat(300);

            // when
            String result = policy.compose(longFirst, 3);

            // then
            assertThat(result).hasSize(255);
            assertThat(result).endsWith(" 외 3개");
            assertThat(result).startsWith("라".repeat(255 - " 외 3개".length()));
        }
    }

    @Nested
    class 유니코드_절단 {

        @Test
        void 서로게이트_페어를_반토막_내지_않는다() {
            // given — 이모지(UTF-16 2유닛)가 상한 255 한가운데 [254,256)에 걸친다
            String name = "가".repeat(254) + "😀";

            // when & then
            assertThat(policy.fromNotionTitle(name)).isEqualTo("가".repeat(254));
        }

        @Test
        void 상한이_정상_자소_경계면_이모지를_보존한다() {
            // given — 이모지가 [253,255)에 있어 255가 자소 경계, 뒤의 "나"만 잘려야 한다
            String name = "가".repeat(253) + "😀" + "나";

            // when & then
            assertThat(policy.fromNotionTitle(name)).isEqualTo("가".repeat(253) + "😀");
        }

        @Test
        void ZWJ_이모지_시퀀스를_중간에서_자르지_않는다() {
            // given — 가족 이모지(8유닛)가 [250,258)에 걸쳐 클러스터 전체가 탈락해야 한다
            String name = "가".repeat(250) + "👨‍👩‍👧";

            // when & then
            assertThat(policy.fromNotionTitle(name)).isEqualTo("가".repeat(250));
        }

        @Test
        void 결합_문자를_기저_문자와_분리하지_않는다() {
            // given — 합성형이 없는 x + U+0301(NFC 로도 2유닛)이 [254,256)에 걸쳐 자소 하나로 탈락해야 한다
            String name = "가".repeat(254) + "x\u0301";

            // when & then
            assertThat(policy.fromNotionTitle(name)).isEqualTo("가".repeat(254));
        }

        @Test
        void compose도_자소_경계에서_자른다() {
            // given — " 외 10개"(6유닛)로 base 상한이 홀수(249)가 되어 이모지 경계와 어긋난다
            String longFirst = "😀".repeat(200);

            // when
            String result = policy.compose(longFirst, 10);

            // then — 자소 경계 248(이모지 124개)까지만 남고 접미사가 보존된다
            assertThat(result).isEqualTo("😀".repeat(124) + " 외 10개");
            assertThat(result).hasSizeLessThanOrEqualTo(255);
        }
    }
}
