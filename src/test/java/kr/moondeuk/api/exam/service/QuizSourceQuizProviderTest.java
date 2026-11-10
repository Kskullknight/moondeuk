package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.SourceQuiz;
import kr.moondeuk.api.exam.service.SourceQuizPort.ExamSource;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class QuizSourceQuizProviderTest {

    InMemoryFolderRepository folderRepository;
    QuizSourceQuizProvider provider;

    @BeforeEach
    void setUp() {
        folderRepository = new InMemoryFolderRepository();
        provider = new QuizSourceQuizProvider(folderRepository);
    }

    private static QuizCommand mcq(String question, String answer) {
        return new QuizCommand(question, answer,
                List.of(answer, answer + "-1", answer + "-2", answer + "-3"));
    }

    private QuizFolder saveFolder(String owner, String name, QuizCommand... commands) {
        QuizFolder folder = QuizFolder.create(owner, SourceType.FILE, "file-1", name, List.of(commands)).folder();
        folderRepository.save(folder);
        return folder;
    }

    @Test
    void 퀴즈의_저장된_보기를_소스로_내려준다() {
        QuizFolder folder = saveFolder("owner-1", "CS", mcq("q1", "a1"), mcq("q2", "a2"));

        ExamSource src = provider.fetchQuizzes("owner-1", List.of(folder.getId()));

        assertThat(src.folderNames()).containsExactly("CS");
        assertThat(src.sourceQuizzes()).hasSize(2);
        SourceQuiz first = src.sourceQuizzes().get(0);
        assertThat(first.choices()).hasSize(4);
        // 저장 순서는 생성 시 셔플되므로(DEV-420) 정답 번호가 정답 텍스트를 가리키는지로 검증한다
        assertThat(first.choices().get(first.answerNumber())).isEqualTo("a1");
        assertThat(first.sourceRef()).isEqualTo("CS");
    }

    @Test
    void 출처가_기록된_퀴즈는_sourceRef가_소스_이름이다() {
        // DEV-373: 폴더명이 아니라 생성 원본 소스 이름 — 폴더 개명에도 출처가 어긋나지 않는다.
        QuizFolder folder = QuizFolder.create("owner-1", SourceType.NOTION, "file-1", "CS",
                List.of(mcq("q1", "a1").withSource("file-1", "운영체제 3장", SourceType.NOTION))).folder();
        folderRepository.save(folder);

        ExamSource src = provider.fetchQuizzes("owner-1", List.of(folder.getId()));

        assertThat(src.sourceQuizzes()).singleElement()
                .satisfies(quiz -> assertThat(quiz.sourceRef()).isEqualTo("운영체제 3장"));
    }

    @Test
    void 다른_사용자의_폴더는_제외한다() {
        QuizFolder folder = saveFolder("owner-2", "남의 폴더", mcq("q", "a"));

        ExamSource src = provider.fetchQuizzes("owner-1", List.of(folder.getId()));

        assertThat(src.folderNames()).isEmpty();
        assertThat(src.sourceQuizzes()).isEmpty();
    }

    @Test
    void 보기가_없는_퀴즈는_제외한다() {
        QuizFolder folder = saveFolder("owner-1", "혼합", mcq("있음", "a"), new QuizCommand("보기없음", "b"));

        ExamSource src = provider.fetchQuizzes("owner-1", List.of(folder.getId()));

        assertThat(src.sourceQuizzes()).hasSize(1);
        assertThat(src.sourceQuizzes().get(0).question()).isEqualTo("있음");
    }

    @Test
    void 생성_중인_폴더는_출제하지_않는다() {
        // DEV-694: 큐 경로는 문항을 묶음마다 붙인다 — 생성이 끝나기 전 일부 문항만으로 모의고사를 만들지 않는다
        QuizFolder done = saveFolder("owner-1", "완성", mcq("q", "a"));
        QuizFolder generating = QuizFolder.reconstitute("folder-gen", "owner-1", List.of(), "생성 중", true, false,
                java.time.Instant.now(), java.time.Instant.now(), done.getQuizzes(), "job-gen");
        folderRepository.save(generating);

        ExamSource src = provider.fetchQuizzes("owner-1", List.of(generating.getId()));

        assertThat(src.folderNames()).isEmpty();
        assertThat(src.sourceQuizzes()).isEmpty();
    }

    @Test
    void 비활성_폴더의_퀴즈도_출제한다() {
        // DEV-344: 활성 토글은 복습 큐 제외 용도 — 모의고사 출제와 무관.
        QuizFolder folder = saveFolder("owner-1", "비활성", mcq("q", "a"));
        folder.deactivate();
        folderRepository.save(folder);

        ExamSource src = provider.fetchQuizzes("owner-1", List.of(folder.getId()));

        assertThat(src.sourceQuizzes()).hasSize(1);
    }

    static class InMemoryFolderRepository implements QuizFolderRepository {

        // DEV-634 재생성 상태 — 이 페이크는 쓰지 않는다.
        @Override
        public RegenerationState regenerationState(String folderId) {
            return new RegenerationState(null, null);
        }

        @Override
        public boolean claimRegeneration(String folderId, String jobId, java.time.Instant reportCompletedAt) {
            return true;
        }

        @Override
        public void releaseRegeneration(String folderId, String jobId) {
        }

        @Override
        public void markRegenerated(String folderId, java.time.Instant now) {
        }

        private final Map<String, QuizFolder> store = new HashMap<>();

        @Override
        public QuizFolder save(QuizFolder folder) {
            store.put(folder.getId(), folder);
            return folder;
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.ofNullable(store.get(folderId));
        }

        @Override
        public List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream().filter(folder -> folder.isOwnedBy(memberId)).toList();
        }

        @Override
        public void delete(QuizFolder folder) {
            store.remove(folder.getId());
        }
    }
}
