package kr.moondeuk.api.review.quiz.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.quiz.domain.QuizFolderSource;

// 생성 중 폴더(DEV-694) — 큐 경로는 잡 시작 시 문항 없는 폴더를 먼저 만들고, 묶음이 필터를 통과할 때마다 문항을 붙인다.
// 생성이 끝날 때까지 generatingJobId 가 남아 사용자 편집을 막는다.
class QuizFolderGeneratingTest {

    @Nested
    class 빈_폴더_생성 {

        @Test
        void 문항_없이_생성_중인_활성_폴더를_만들고_소스를_모두_담는다() {
            // given
            List<QuizFolderSource> sources = List.of(new QuizFolderSource("file-1", SourceType.FILE),
                    new QuizFolderSource("page-1", SourceType.NOTION));

            // when
            QuizFolder folder = QuizFolder.createEmpty("member-1", "1주차", sources, "job-1");

            // then
            assertThat(folder.getId()).isNotBlank();
            assertThat(folder.getMemberId()).isEqualTo("member-1");
            assertThat(folder.getName()).isEqualTo("1주차");
            assertThat(folder.isActive()).isTrue();
            assertThat(folder.getQuizzes()).isEmpty();
            assertThat(folder.getSources()).containsExactlyElementsOf(sources);
            assertThat(folder.getGeneratingJobId()).isEqualTo("job-1");
            assertThat(folder.isGenerating()).isTrue();
        }

        @Test
        void 문항과_함께_만든_폴더는_생성_중이_아니다() {
            // given & when
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "노트",
                    List.of(new QuizCommand("Q?", "A", List.of("A", "B")))).folder();

            // then
            assertThat(folder.getGeneratingJobId()).isNull();
            assertThat(folder.isGenerating()).isFalse();
        }
    }
}
