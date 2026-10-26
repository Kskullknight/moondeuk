package kr.moondeuk.api.review.quiz.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizFolderRenameTest {

    private QuizFolder folder() {
        return QuizFolder.create("member-1", SourceType.FILE, "file-1", "원래 이름",
                List.of(new QuizCommand("DDD란?", "도메인 주도 설계"))).folder();
    }

    @Test
    void 이름을_수정하면_이름과_수정시각이_갱신된다() {
        // given
        QuizFolder folder = folder();
        Instant before = folder.getUpdatedAt();

        // when
        folder.rename("새 이름");

        // then
        assertThat(folder.getName()).isEqualTo("새 이름");
        assertThat(folder.getUpdatedAt()).isAfterOrEqualTo(before);
    }

    @Test
    void 자모_분리형_NFD_이름은_완성형_NFC로_정규화되어_저장된다() {
        // given — PATCH 경로는 FolderNamingPolicy 를 거치지 않으므로 도메인이 직접 보장한다(DEV-674)
        QuizFolder folder = folder();

        // when
        folder.rename("\u1105\u1172\u1109\u1165\u11BC");

        // then
        assertThat(folder.getName()).isEqualTo("\uB958\uC131");
    }

    @Test
    void 빈_이름이면_IllegalArgumentException을_던진다() {
        // given
        QuizFolder folder = folder();

        // when & then
        assertThatThrownBy(() -> folder.rename("   "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> folder.rename(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(folder.getName()).isEqualTo("원래 이름");
    }
}
