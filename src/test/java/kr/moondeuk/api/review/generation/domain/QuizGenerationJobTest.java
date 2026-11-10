package kr.moondeuk.api.review.generation.domain;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuizGenerationJobTest {

    QuizGenerationJob job() {
        return QuizGenerationJob.start("member-1", "1주차 노트",
                List.of(new QuizGenerationJob.JobFile("file-1", "노트.pdf")));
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
            assertThat(job.getFolderName()).isEqualTo("1주차 노트");
            assertThat(job.getFiles()).hasSize(1);
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.PENDING);
            assertThat(job.getProgress()).isZero();
            assertThat(job.getFolderId()).isNull();
            assertThat(job.getErrorMessage()).isNull();
        }
    }

    @Nested
    class 큐_경로 {

        @Test
        void 기본_실행_경로는_ASYNC_이고_큐_경로로_바꿀_수_있다() {
            // given
            QuizGenerationJob job = job();

            // when
            QuizGenerationJob.Pipeline before = job.getPipeline();
            job.useQueuePipeline();

            // then
            assertThat(before).isEqualTo(QuizGenerationJob.Pipeline.ASYNC);
            assertThat(job.getPipeline()).isEqualTo(QuizGenerationJob.Pipeline.QUEUE);
        }

        @Test
        void 진행_중에_폴더를_붙이면_상태와_진행률은_그대로_폴더_ID_만_응답에_나간다() {
            // given — 큐 경로는 잡 시작 시 폴더를 먼저 만들고 문항을 묶음마다 공개한다(DEV-694)
            QuizGenerationJob job = job();
            job.useQueuePipeline();
            job.run();

            // when
            job.attachFolder("folder-1");

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
            assertThat(job.getProgress()).isZero();
            assertThat(job.getFolderId()).isEqualTo("folder-1");
        }

        @Test
        void 폴더를_붙인_잡이_실패하면_폴더_ID_는_지워진다() {
            // given
            QuizGenerationJob job = job();
            job.useQueuePipeline();
            job.run();
            job.attachFolder("folder-1");

            // when
            job.fail(QuizGenerationFailureCode.AI_ERROR, "실패");

            // then
            assertThat(job.getFolderId()).isNull();
        }

        @Test
        void ASYNC_잡에는_진행_중_폴더를_붙일_수_없다() {
            // given
            QuizGenerationJob job = job();
            job.run();

            // when & then
            assertThatThrownBy(() -> job.attachFolder("folder-1")).isInstanceOf(IllegalStateException.class);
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
        void 파일_성공_시_진행률이_폴더_저장_전_상한_95로_갱신된다() {
            // given
            QuizGenerationJob job = job();
            job.run();

            // when
            job.fileSucceeded("file-1");

            // then
            assertThat(job.getProgress()).isEqualTo(95);
        }

        @Test
        void 성공하면_SUCCEEDED와_진행률_100과_폴더_id가_기록된다() {
            // given
            QuizGenerationJob job = job();
            job.run();
            job.fileSucceeded("file-1");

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
        void 성공_표시_뒤_실패로_덮으면_folderId는_비고_진행률은_성공_직전으로_돌아간다() {
            // given — 재생성 교체 트랜잭션 안에서 succeed 했지만 커밋이 롤백됐다(DEV-634)
            QuizGenerationJob job = QuizGenerationJob.startRegeneration("member-1", "폴더", "folder-1", "report-1");
            job.run();
            job.progressTo(95);
            job.succeed("folder-1");

            // when
            job.fail(QuizGenerationFailureCode.UNKNOWN, "교체 실패");

            // then — API 계약: folderId 는 성공 시만
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getFolderId()).isNull();
            assertThat(job.getProgress()).isEqualTo(95);
        }

        @Test
        void 끝나지_않은_잡인지_판정한다() {
            // given
            QuizGenerationJob pending = job();
            QuizGenerationJob succeeded = job();
            succeeded.run();
            succeeded.fileSucceeded("file-1");
            succeeded.succeed("folder-1");

            // when & then
            assertThat(pending.isUnfinished()).isTrue();
            assertThat(succeeded.isUnfinished()).isFalse();
        }

        @Test
        void 파일_실패_목록이_반환된다() {
            // given
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "폴더명",
                    List.of(new QuizGenerationJob.JobFile("file-1", "노트.pdf"),
                            new QuizGenerationJob.JobFile("file-2", "슬라이드.pptx")));
            job.run();

            // when
            job.fileSucceeded("file-1");
            job.fileFailed("file-2", "파싱 실패");

            // then
            assertThat(job.failedFileNames()).containsExactly("슬라이드.pptx");
            assertThat(job.succeededFileIds()).containsExactly("file-1");
            assertThat(job.hasAnySucceededFile()).isTrue();
        }

        @Test
        void 파일_실패_상세에_이름과_실패_사유가_담긴다() {
            // given
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "폴더명",
                    List.of(new QuizGenerationJob.JobFile("file-1", "노트.pdf"),
                            new QuizGenerationJob.JobFile("file-2", "슬라이드.pptx")));
            job.run();

            // when
            job.fileSucceeded("file-1");
            job.fileFailed("file-2", "원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다.");

            // then
            assertThat(job.failedFileDetails())
                    .containsExactly(new QuizGenerationJob.FailedFile(
                            "슬라이드.pptx", "원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다."));
        }

        @Test
        void 없는_파일_ID면_예외를_던진다() {
            // given
            QuizGenerationJob job = job();

            // when & then
            assertThatThrownBy(() -> job.fileSucceeded("ghost"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    // 잡 진행률 = max(이전, ⌊95 × 파일 진행률 평균⌋), 끝난 파일은 100 으로 친다. 100 은 폴더 저장(succeed)에서만 (DEV-655)
    @Nested
    class 파일_진행률 {

        QuizGenerationJob twoFiles() {
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "노트",
                    List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf"),
                            new QuizGenerationJob.JobFile("file-2", "b.md")));
            job.run();
            return job;
        }

        @Test
        void 파일_진행률_평균에_95를_곱해_내림한다() {
            // given
            QuizGenerationJob job = twoFiles();

            // when
            job.fileProgressed("file-1", 50);

            // then — 95 × 50 / 200 = 23.75
            assertThat(job.getProgress()).isEqualTo(23);
        }

        @Test
        void 끝난_파일은_100으로_계산한다() {
            // given
            QuizGenerationJob job = twoFiles();
            job.fileProgressed("file-2", 40);

            // when
            job.fileFailed("file-1", "실패");

            // then — 95 × (100 + 40) / 200 = 66.5
            assertThat(job.getProgress()).isEqualTo(66);
        }

        @Test
        void 낮은_파일_진행률이_와도_잡_진행률은_줄지_않는다() {
            // given
            QuizGenerationJob job = twoFiles();
            job.fileProgressed("file-1", 60);

            // when
            job.fileProgressed("file-1", 30);

            // then — 95 × 60 / 200 = 28.5
            assertThat(job.getProgress()).isEqualTo(28);
        }

        @Test
        void 끝난_파일에_늦게_온_진행률은_무시한다() {
            // given
            QuizGenerationJob job = twoFiles();
            job.fileSucceeded("file-1");

            // when
            job.fileProgressed("file-1", 10);

            // then — 95 × 100 / 200 = 47.5
            assertThat(job.getProgress()).isEqualTo(47);
        }

        @Test
        void 모든_파일이_100이어도_폴더_저장_전에는_95다() {
            // given
            QuizGenerationJob job = job();
            job.run();

            // when
            job.fileProgressed("file-1", 100);

            // then
            assertThat(job.getProgress()).isEqualTo(95);
        }

        @Test
        void 상한_100을_넘는_진행률은_100으로_본다() {
            // given
            QuizGenerationJob job = twoFiles();

            // when
            job.fileProgressed("file-1", 150);

            // then — 95 × 100 / 200 = 47.5
            assertThat(job.getProgress()).isEqualTo(47);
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

    @Nested
    class 실패_사유_코드 {

        @Test
        void 파일_실패는_코드와_문구를_함께_기록한다() {
            QuizGenerationJob job = job();
            job.run();

            job.fileFailed("file-1", QuizGenerationFailureCode.EMPTY_CONTENT, "원본 자료에 콘텐츠가 없어");

            assertThat(job.failedFileDetails()).containsExactly(
                    new QuizGenerationJob.FailedFile("노트.pdf", QuizGenerationFailureCode.EMPTY_CONTENT,
                            "원본 자료에 콘텐츠가 없어"));
        }

        @Test
        void 코드_없는_구_시그니처는_UNKNOWN으로_기록한다() {
            QuizGenerationJob job = job();
            job.run();

            job.fileFailed("file-1", "err");
            job.fail("전체 실패");

            assertThat(job.failedFileDetails().get(0).failureCode()).isEqualTo(QuizGenerationFailureCode.UNKNOWN);
            assertThat(job.getFailureCode()).isEqualTo(QuizGenerationFailureCode.UNKNOWN);
        }

        @Test
        void 전_파일_사유가_하나로_모이면_그_코드가_잡_전체_코드다() {
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "폴더",
                    List.of(new QuizGenerationJob.JobFile("f1", "a"), new QuizGenerationJob.JobFile("f2", "b")));
            job.fileFailed("f1", QuizGenerationFailureCode.EMPTY_CONTENT, "x");
            job.fileFailed("f2", QuizGenerationFailureCode.EMPTY_CONTENT, "x");

            assertThat(job.overallFailureCode()).isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
        }

        @Test
        void 사유가_갈리면_UNKNOWN이다() {
            QuizGenerationJob job = QuizGenerationJob.start("member-1", "폴더",
                    List.of(new QuizGenerationJob.JobFile("f1", "a"), new QuizGenerationJob.JobFile("f2", "b")));
            job.fileFailed("f1", QuizGenerationFailureCode.EMPTY_CONTENT, "x");
            job.fileFailed("f2", QuizGenerationFailureCode.AI_ERROR, "y");

            assertThat(job.overallFailureCode()).isEqualTo(QuizGenerationFailureCode.UNKNOWN);
        }

        @Test
        void 예외_타입에서_코드를_고른다() {
            assertThat(QuizGenerationFailureCode.from(new kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException()))
                    .isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
            assertThat(QuizGenerationFailureCode.from(new kr.moondeuk.api.review.generation.exception.InvalidQuizChoicesException()))
                    .isEqualTo(QuizGenerationFailureCode.INVALID_CHOICES);
            assertThat(QuizGenerationFailureCode.from(new RuntimeException("?")))
                    .isEqualTo(QuizGenerationFailureCode.UNKNOWN);
        }
    }
}
