package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import lombok.Getter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;


@Getter
public class QuizFolder {

    String id;
    String memberId;
    List<QuizFolderSource> sources;
    String name;
    boolean active;
    Instant createdAt;
    Instant updatedAt;
    List<Quiz> quizzes;
    // 가입 시 시드되는 예시 폴더 여부(DEV-394) — 클라이언트가 잠금화면 큐에서만 제외한다.
    boolean example;

    QuizFolder(String id, String memberId, List<QuizFolderSource> sources,
               String name, boolean active, Instant createdAt, Instant updatedAt,
               List<Quiz> quizzes) {
        this.id = id;
        this.memberId = memberId;
        this.sources = sources;
        this.name = name;
        this.active = active;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.quizzes = quizzes;
    }

    public static QuizFolderCreation create(String memberId, String name,
                                            List<QuizFolderSource> sources, List<QuizCommand> commands) {
        // TODO: UUID V7로 변경해야함
        String folderId = UUID.randomUUID().toString();
        Instant now = Instant.now();

        List<Quiz> quizzes = new ArrayList<>();
        int skippedCount = 0;
        for (QuizCommand command : commands) {
            if (!command.isValid()) {
                skippedCount++;
                continue;
            }
            quizzes.add(QuizFolder.draftToQuiz(command, folderId, now));
        }

        if (quizzes.isEmpty()) {
            throw new NoValidQuizException();
        }

        QuizFolder folder = new QuizFolder(folderId, memberId, new ArrayList<>(sources),
                name, true, now, now, quizzes);
        return new QuizFolderCreation(folder, skippedCount);
    }

    // 예시 폴더(DEV-394) — 원천 소스 없이 앱이 정의한 콘텐츠로 만든다. 그 외 동작은 일반 폴더와 동일.
    public static QuizFolder createExample(String memberId, String name, List<QuizCommand> commands) {
        QuizFolder folder = create(memberId, name, List.of(), commands).folder();
        folder.example = true;
        return folder;
    }

    // 단일 소스 폴더 — 기존 호출부 호환용 위임
    public static QuizFolderCreation create(String memberId, SourceType sourceType, String fileId,
                                            String name, List<QuizCommand> commands) {
        return create(memberId, name, List.of(new QuizFolderSource(fileId, sourceType)), commands);
    }

    public static QuizFolder reconstitute(String id, String memberId, List<QuizFolderSource> sources,
                                          String name, boolean active, boolean example,
                                          Instant createdAt, Instant updatedAt, List<Quiz> quizzes) {
        QuizFolder folder = new QuizFolder(id, memberId, new ArrayList<>(sources), name, active,
                createdAt, updatedAt, new ArrayList<>(quizzes));
        folder.example = example;
        return folder;
    }

    public static Quiz draftToQuiz(QuizCommand command, String folderId, Instant now) {
        // 보기 순서는 저장 전에 셔플한다(DEV-420) — LLM·시드 커맨드 모두 정답을 첫 보기로 내는
        // 경향이 있고, 모의고사가 저장 순서를 그대로 복사해 정답이 1번에 몰린다.
        List<String> choices = new ArrayList<>(command.choices());
        Collections.shuffle(choices);
        // 정답 텍스트를 보기 번호로 환산해 저장한다(정답 검증은 생성/추가 시점에 선행).
        int answerNumber = choices.indexOf(command.answer());
        return new Quiz(UUID.randomUUID().toString(), folderId,
                command.question(), choices, answerNumber, true,
                command.sourceFileId(), command.sourceName(), command.sourceType(), now, now);
    }


    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    public void rename(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("폴더 이름은 비어 있을 수 없습니다.");
        }
        this.name = name;
        this.updatedAt = Instant.now();
    }

    // 폴더 활성/비활성은 하위 퀴즈 전체에 전파된다 (FR-QUIZ-14/15, NFR-08)
    public void activate() {
        changeActive(true);
    }

    public void deactivate() {
        changeActive(false);
    }

    private void changeActive(boolean active) {
        this.active = active;
        quizzes.forEach(quiz -> quiz.changeActive(active));
        this.updatedAt = Instant.now();
    }

    public void editQuizQuestion(String quizId, String newQuestion) {
        Quiz quiz = this.getQuiz(quizId)
                .orElseThrow(() -> new QuizNotFoundException(quizId));
        quiz.editQuestion(newQuestion);
    }

    public void editQuizAnswer(String quizId, String newAnswer) {
        Quiz quiz = this.getQuiz(quizId)
                .orElseThrow(() -> new QuizNotFoundException(quizId));
        quiz.editAnswer(newAnswer);
    }

    public Optional<Quiz> getQuiz(String quizId){
        return quizzes.stream()
                .filter(q -> q.getId().equals(quizId))
                .findFirst();
    }

    public Quiz addQuiz(QuizCommand draft) {
        if (!Quiz.isValidQuestion(draft.question())) {
            throw new EmptyQuizQuestionException();
        }
        if (!Quiz.isValidAnswer(draft.answer())) {
            throw new EmptyQuizAnswerException();
        }
        // 비즈니스 정책: 퀴즈는 유효한 객관식 보기를 가져야 한다(보기 없음은 오류).
        if (!draft.hasValidChoices()) {
            throw new EmptyQuizChoicesException();
        }
        Quiz quiz = QuizFolder.draftToQuiz(draft, this.id, Instant.now());
        // quiz.active는 폴더 활성 상태의 파생 플래그 — 비활성 폴더의 새 퀴즈는 비활성으로 시작
        if (!this.active) {
            quiz.changeActive(false);
        }
        quizzes.add(quiz);
        return quiz;
    }

    public void removeQuiz(String quizId) {
        boolean removed = quizzes.removeIf(q -> q.getId().equals(quizId));
        if (!removed) {
            throw new QuizNotFoundException(quizId);
        }
    }
}
