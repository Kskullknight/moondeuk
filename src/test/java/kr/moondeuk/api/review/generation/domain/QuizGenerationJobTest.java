package kr.moondeuk.api.review.generation.domain;

import kr.moondeuk.api.review.quiz.domain.SourceType;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QuizGenerationJobTest {

    QuizGenerationJob job() {
        return QuizGenerationJob.start("member-1", SourceType.FILE, "file-1");
    }

    @Nested
    class 잡_생성 {

        @Test
        void 시작하면_PENDING_상태와_진행률_0으로_생성된다() {
            // when
            QuizGenerationJob job = job();

            // then
            assertThat(job.getId()).isNotBlank();
            assertThat(job.getMemberId()).isEqualTo("member-1");
            assertThat(job.getSourceType()).isEqualTo(SourceType.FILE);
            assertThat(job.getSourceReference()).isEqualTo("file-1");
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.PENDING);
            assertThat(job.getProgress()).isZero();
            assertThat(job.getFolderId()).isNull();
            assertThat(job.getErrorMessage()).isNull();
        }
    }

    @Nested
    class 상태_전이 {

        @Test
        void 실행하면_RUNNING이_된다() {
            // given
            QuizGenerationJob job = job();

            // when
            job.run();

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
        }

        @Test
        void 진행률을_갱신한다() {
            // given
            QuizGenerationJob job = job();
            job.run();

            // when
            job.updateProgress(50);

            // then
            assertThat(job.getProgress()).isEqualTo(50);
        }

        @Test
        void 성공하면_SUCCEEDED와_진행률_100과_폴더_id가_기록된다() {
            // given
            QuizGenerationJob job = job();
            job.run();

            // when
            job.succeed("folder-1");

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(job.getProgress()).isEqualTo(100);
            assertThat(job.getFolderId()).isEqualTo("folder-1");
            assertThat(job.getErrorMessage()).isNull();
        }

        @Test
        void 실패하면_FAILED와_에러_메시지가_기록된다() {
            // given
            QuizGenerationJob job = job();
            job.run();

            // when
            job.fail("노션 연결이 해제되었습니다.");

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getErrorMessage()).isEqualTo("노션 연결이 해제되었습니다.");
            assertThat(job.getFolderId()).isNull();
        }

        @Test
        void 끝나지_않은_잡인지_판정한다() {
            // given
            QuizGenerationJob pending = job();
            QuizGenerationJob succeeded = job();
            succeeded.run();
            succeeded.succeed("folder-1");

            // when & then
            assertThat(pending.isUnfinished()).isTrue();
            assertThat(succeeded.isUnfinished()).isFalse();
        }
    }

    @Nested
    class 소유권_판정 {

        @Test
        void 잡을_만든_회원이면_소유자다() {
            // when & then
            assertThat(job().isOwnedBy("member-1")).isTrue();
            assertThat(job().isOwnedBy("member-2")).isFalse();
        }
    }
}
