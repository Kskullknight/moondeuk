package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.quiz.application.dto.FolderQueueQuiz;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

// 폴더 큐(DEV-648): 폴더 한 곳의 퀴즈 전부를 잠금화면 기본 큐로 준다.
// review_card(FSRS)·review_log 는 보지 않는다 — 폴더 애그리거트만으로 응답이 완성된다.
// 존재·소유 판정은 다른 폴더 API 와 같다: 없는(소프트 삭제 포함) 폴더 404, 남의 폴더 403.
@Service
@RequiredArgsConstructor
public class FolderQueueService {

    private final QuizFolderRepository folderRepository;
    private final FolderCycleProgressReader cycleProgressReader;

    @Transactional(readOnly = true)
    public List<FolderQueueQuiz> queue(String memberId, String folderId) {
        QuizFolder folder = folderRepository.findById(folderId)
                .orElseThrow(() -> new QuizFolderNotFoundException(folderId));
        if (!folder.isOwnedBy(memberId)) {
            throw new QuizFolderAccessDeniedException();
        }
        // 비활성 폴더는 잠금화면 출제 대상이 아니다 — 다른 큐 API 와 같은 필터. 소프트 삭제 퀴즈는 저장소가 이미 뺐다.
        if (!folder.isActive()) {
            return List.of();
        }
        // 이번 회독에 푼 퀴즈 — 서버가 정본인 진행(클라는 이걸로 로컬 이어풀기를 시드한다).
        Set<String> solvedInCycle = cycleProgressReader.solvedQuizIdsInCycle(folderId);
        // 정렬: 퀴즈 id 오름차순(사용자 지정, 변경 가능).
        return folder.getQuizzes().stream()
                .filter(Quiz::isActive)
                .sorted(Comparator.comparing(Quiz::getId))
                .map(quiz -> new FolderQueueQuiz(quiz.getId(), quiz.getQuestion(), quiz.getAnswer(),
                        quiz.getSourceFileId(), quiz.getSourceName(), quiz.getSourceType(), folder.isExample(),
                        quiz.getChoices(), solvedInCycle.contains(quiz.getId())))
                .toList();
    }
}
