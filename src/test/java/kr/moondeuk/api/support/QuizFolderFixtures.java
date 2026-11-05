package kr.moondeuk.api.support;

import java.util.ArrayList;
import java.util.List;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;

/** 테스트용 퀴즈 폴더 생성 — 질문 q{i}, 정답 a-q{i}, 보기 4개(a~d-q{i}). 저장은 호출부가 한다. */
public final class QuizFolderFixtures {
    private QuizFolderFixtures() {
    }

    public static QuizFolder newFolder(String memberId, String name, int quizCount) {
        List<QuizCommand> commands = new ArrayList<>(quizCount);
        for (int i = 0; i < quizCount; i++) {
            String q = "q" + i;
            commands.add(new QuizCommand(q, "a-" + q, List.of("a-" + q, "b-" + q, "c-" + q, "d-" + q),
                    "file-1", "자료.pdf", SourceType.FILE));
        }
        return QuizFolder.create(memberId, SourceType.FILE, "file-1", name, commands).folder();
    }
}
