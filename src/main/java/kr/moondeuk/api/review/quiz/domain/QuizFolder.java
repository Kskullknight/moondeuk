package kr.moondeuk.api.review.quiz.domain;

import kr.moondeuk.api.review.quiz.exception.EmptyQuizAnswerException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizChoicesException;
import kr.moondeuk.api.review.quiz.exception.EmptyQuizQuestionException;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderGeneratingException;
import kr.moondeuk.api.review.quiz.exception.QuizNotFoundException;
import lombok.Getter;

import java.text.Normalizer;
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
    // 구 가입 시드 예시 폴더 여부(DEV-394) — 시드는 제거됐고(DEV-512) 새로 생기지 않지만,
    // 마이그레이션 전 잔존 데이터와 구버전 클라이언트 필터 호환을 위해 플래그는 유지한다.
    boolean example;
    // 리그 문제집이면 LEAGUE(리그 v3) — 새 폴더는 NORMAL
    QuizFolderPurpose purpose = QuizFolderPurpose.NORMAL;
    // 생성 중 표식(DEV-694) — 큐 경로는 잡 시작 시 문항 없는 폴더를 먼저 만들고 묶음마다 문항을 붙인다. 잡이 끝나면 null.
    // 값이 있는 동안 사용자 편집·모의고사·재생성·리포트 주기 완료를 막는다.
    String generatingJobId;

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

    // 생성 중 빈 폴더(DEV-694) — 문항 0 개 불변식(create)의 예외. 문항은 큐 워커가 묶음마다 붙이고, 0 개로 끝나면 잡 마무리가 폴더를 지운다
    public static QuizFolder createEmpty(String memberId, String name, List<QuizFolderSource> sources,
                                         String generatingJobId) {
        Instant now = Instant.now();
        QuizFolder folder = new QuizFolder(UUID.randomUUID().toString(), memberId, new ArrayList<>(sources), name,
                true, now, now, new ArrayList<>());
        folder.generatingJobId = generatingJobId;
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

    public static QuizFolder reconstitute(String id, String memberId, List<QuizFolderSource> sources,
                                          String name, boolean active, boolean example, QuizFolderPurpose purpose,
                                          Instant createdAt, Instant updatedAt, List<Quiz> quizzes) {
        QuizFolder folder = reconstitute(id, memberId, sources, name, active, example, createdAt, updatedAt, quizzes);
        folder.purpose = purpose;
        return folder;
    }

    // 생성 중 표식까지 되살린다(DEV-694)
    public static QuizFolder reconstitute(String id, String memberId, List<QuizFolderSource> sources,
                                          String name, boolean active, boolean example,
                                          Instant createdAt, Instant updatedAt, List<Quiz> quizzes,
                                          String generatingJobId) {
        return reconstitute(id, memberId, sources, name, active, example, QuizFolderPurpose.NORMAL,
                createdAt, updatedAt, quizzes, generatingJobId);
    }

    // 용도(리그 v3)와 생성 중 표식(DEV-694)을 함께 되살린다 — 저장소가 쓴다
    public static QuizFolder reconstitute(String id, String memberId, List<QuizFolderSource> sources,
                                          String name, boolean active, boolean example, QuizFolderPurpose purpose,
                                          Instant createdAt, Instant updatedAt, List<Quiz> quizzes,
                                          String generatingJobId) {
        QuizFolder folder = reconstitute(id, memberId, sources, name, active, example, purpose,
                createdAt, updatedAt, quizzes);
        folder.generatingJobId = generatingJobId;
        return folder;
    }

    public boolean isGenerating() {
        return generatingJobId != null;
    }

    // 사용자 편집(이름·활성·삭제·문항) 전 확인 — 생성 중이면 거부한다(DEV-694)
    public void requireNotGenerating() {
        if (isGenerating()) {
            throw new QuizFolderGeneratingException(id, generatingJobId);
        }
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
                command.sourceFileId(), command.sourceName(), command.sourceType(),
                command.topicId(), command.conceptId(), command.evidenceSentence(), command.evidencePages(),
                now, now);
    }


    public boolean isLeagueFolder() {
        return purpose == QuizFolderPurpose.LEAGUE;
    }

    // 리그 출제용으로 생성된 폴더로 표시한다(저장 전, 생성 파이프라인)
    public void markAsLeagueFolder() {
        this.purpose = QuizFolderPurpose.LEAGUE;
    }

    // 리그가 취소돼 일반 문제집이 된다 — 복습 카드 초기화는 호출부 몫
    public void releaseFromLeague() {
        this.purpose = QuizFolderPurpose.NORMAL;
        this.updatedAt = Instant.now();
    }

    public boolean isOwnedBy(String memberId) {
        return this.memberId.equals(memberId);
    }

    // PATCH 경로는 FolderNamingPolicy 를 거치지 않으므로 NFC 정규화를 도메인이 직접 보장한다(DEV-674)
    public void rename(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("폴더 이름은 비어 있을 수 없습니다.");
        }
        this.name = Normalizer.normalize(name, Normalizer.Form.NFC);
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
