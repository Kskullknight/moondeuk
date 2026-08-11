package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

class QuizFolderCreateTest {

    @Test
    void draft_목록으로_폴더와_퀴즈들을_생성한다() {
        List<QuizCommand> drafts = List.of(
                new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")),
                new QuizCommand("TDD란?", "테스트 주도 개발", java.util.List.of("테스트 주도 개발", "테스트 주도 개발-b2", "테스트 주도 개발-b3", "테스트 주도 개발-b4"))
        );

        QuizFolderCreation creation = QuizFolder.create(
                "member-1", SourceType.FILE, "file-1", "스프링 정리 노트", drafts);

        QuizFolder folder = creation.folder();
        assertThat(creation.skippedCount()).isZero();
        assertThat(folder.getId()).isNotBlank();
        assertThat(folder.getMemberId()).isEqualTo("member-1");
        assertThat(folder.getSources()).hasSize(1);
        assertThat(folder.getSources().get(0).sourceType()).isEqualTo(SourceType.FILE);
        assertThat(folder.getSources().get(0).fileId()).isEqualTo("file-1");
        assertThat(folder.getName()).isEqualTo("스프링 정리 노트");
        assertThat(folder.isActive()).isTrue();
        assertThat(folder.getCreatedAt()).isNotNull();

        assertThat(folder.getQuizzes()).hasSize(2);
        assertThat(folder.getQuizzes())
                .extracting(Quiz::getQuestion, Quiz::getAnswer)
                .containsExactly(
                        tuple("DDD란?", "도메인 주도 설계"),
                        tuple("TDD란?", "테스트 주도 개발"));
        assertThat(folder.getQuizzes())
                .allSatisfy(quiz -> {
                    assertThat(quiz.getId()).isNotBlank();
                    assertThat(quiz.getFolderId()).isEqualTo(folder.getId());
                });
        assertThat(folder.getQuizzes().get(0).getId())
                .isNotEqualTo(folder.getQuizzes().get(1).getId());
    }

    @Test
    void 보기를_셔플해_저장하고_정답_번호를_재계산한다() {
        // 커맨드가 정답을 첫 보기로 실어도(LLM·시드 공통 편향) 저장 위치는 분산돼야 한다 (DEV-420).
        java.util.Set<Integer> positions = new java.util.HashSet<>();
        for (int i = 0; i < 100; i++) {
            QuizFolder folder = QuizFolder.create("member-1", SourceType.FILE, "file-1", "노트",
                    List.of(new QuizCommand("질문", "정답",
                            List.of("정답", "오답1", "오답2", "오답3")))).folder();
            Quiz quiz = folder.getQuizzes().get(0);
            // 불변식 — 보기는 순열 그대로, 정답 번호는 항상 정답 텍스트를 가리킨다
            assertThat(quiz.getChoices()).containsExactlyInAnyOrder("정답", "오답1", "오답2", "오답3");
            assertThat(quiz.getAnswer()).isEqualTo("정답");
            positions.add(quiz.getAnswerNumber());
        }
        // 100회 전부 같은 위치일 확률은 4×(1/4)^100 — 사실상 0
        assertThat(positions.size()).isGreaterThan(1);
    }

    @Test
    void 빈_질문이나_정답을_가진_draft는_건너뛰고_건너뛴_수를_보고한다() {
        List<QuizCommand> drafts = List.of(
                new QuizCommand("DDD란?", "도메인 주도 설계", java.util.List.of("도메인 주도 설계", "도메인 주도 설계-b2", "도메인 주도 설계-b3", "도메인 주도 설계-b4")),
                new QuizCommand("", "정답만 있음", java.util.List.of("정답만 있음", "정답만 있음-b2", "정답만 있음-b3", "정답만 있음-b4")),
                new QuizCommand("질문만 있음", "   ", java.util.List.of("   ", "   -b2", "   -b3", "   -b4")),
                new QuizCommand("TDD란?", "테스트 주도 개발", java.util.List.of("테스트 주도 개발", "테스트 주도 개발-b2", "테스트 주도 개발-b3", "테스트 주도 개발-b4"))
        );

        QuizFolderCreation creation = QuizFolder.create(
                "member-1", SourceType.FILE, "file-1", "노트", drafts);

        assertThat(creation.skippedCount()).isEqualTo(2);
        assertThat(creation.folder().getQuizzes())
                .extracting(Quiz::getQuestion)
                .containsExactly("DDD란?", "TDD란?");
    }

    @Test
    void 유효한_draft가_하나도_없으면_NoValidQuizException을_던진다() {
        List<QuizCommand> drafts = List.of(
                new QuizCommand("", "정답만 있음", java.util.List.of("정답만 있음", "정답만 있음-b2", "정답만 있음-b3", "정답만 있음-b4")),
                new QuizCommand("질문만 있음", null)
        );

        assertThatThrownBy(() -> QuizFolder.create(
                "member-1", SourceType.FILE, "file-1", "노트", drafts))
                .isInstanceOf(NoValidQuizException.class);
    }
}
