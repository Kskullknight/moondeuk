package kr.moondeuk.api.review.generation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;

class GenerationRouterTest {

    private static Content of(FileType type) {
        return Content.create("c", "m", "f." + type.extension(), type, 1L, "https://s3/f");
    }

    @Test
    void v4_모드는_모든_확장자를_WHOLE_FILE로_보낸다() {
        GenerationRouter router = new GenerationRouter("v4", true);
        for (FileType type : FileType.values()) {
            assertThat(router.route(of(type))).isEqualTo(GenerationRoute.WHOLE_FILE);
        }
    }

    @Test
    void cluster_모드_텍스트_변환_비활성이면_md_txt는_CLUSTER_pdf_ppt는_PDF_SLICES_doc_docx는_WHOLE_FILE이다() {
        GenerationRouter router = new GenerationRouter("cluster", false);
        assertThat(router.route(of(FileType.MD))).isEqualTo(GenerationRoute.CLUSTER);
        assertThat(router.route(of(FileType.TXT))).isEqualTo(GenerationRoute.CLUSTER);
        assertThat(router.route(of(FileType.PDF))).isEqualTo(GenerationRoute.PDF_SLICES);
        assertThat(router.route(of(FileType.PPTX))).isEqualTo(GenerationRoute.PDF_SLICES);
        assertThat(router.route(of(FileType.DOC))).isEqualTo(GenerationRoute.WHOLE_FILE);
        assertThat(router.route(of(FileType.DOCX))).isEqualTo(GenerationRoute.WHOLE_FILE);
    }

    @Test
    void cluster_모드_텍스트_변환_활성이면_pdf_ppt는_PDF_TRANSCRIBE다() {
        GenerationRouter router = new GenerationRouter("cluster", true);
        assertThat(router.route(of(FileType.PDF))).isEqualTo(GenerationRoute.PDF_TRANSCRIBE);
        assertThat(router.route(of(FileType.PPT))).isEqualTo(GenerationRoute.PDF_TRANSCRIBE);
        assertThat(router.route(of(FileType.PPTX))).isEqualTo(GenerationRoute.PDF_TRANSCRIBE);
        assertThat(router.route(of(FileType.MD))).isEqualTo(GenerationRoute.CLUSTER);
        assertThat(router.route(of(FileType.DOCX))).isEqualTo(GenerationRoute.WHOLE_FILE);
    }

    @Test
    void staged_모드는_모든_확장자를_STAGED로_보낸다() {
        for (boolean transcribe : new boolean[] {true, false}) {
            GenerationRouter router = new GenerationRouter("staged", transcribe);
            for (FileType type : FileType.values()) {
                assertThat(router.route(of(type))).isEqualTo(GenerationRoute.STAGED);
            }
        }
    }

    @Test
    void 모르는_모드는_기동_시점에_실패한다() {
        assertThatThrownBy(() -> new GenerationRouter("stacked", true)).isInstanceOf(IllegalArgumentException.class);
    }
}
