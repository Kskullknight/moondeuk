package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.review.quiz.application.dto.FolderCycleProgress;
import kr.moondeuk.api.review.quiz.application.dto.FolderSummary;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.quiz.repository.FolderProgressRow;
import kr.moondeuk.api.review.quiz.repository.FolderProgressReader;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class QuizFolderService {

    private final QuizFolderRepository folderRepository;
    private final FolderProgressReader progressReader;
    private final FolderCycleProgressReader cycleProgressReader;

    public List<FolderSummary> list(String memberId) {
        Map<String, Double> progressByFolder = progressReader.progressSumsByMember(memberId).stream()
                .collect(Collectors.toMap(FolderProgressRow::folderId, FolderProgressRow::progressSum));
        List<QuizFolder> folders = folderRepository.findAllByMemberId(memberId);
        Map<String, FolderCycleProgress> cycleByFolder = cycleProgressReader.progressOf(
                folders.stream().map(QuizFolder::getId).toList());
        return folders.stream()
                .map(folder -> new FolderSummary(folder,
                        progressByFolder.getOrDefault(folder.getId(), 0.0),
                        cycleByFolder.getOrDefault(folder.getId(), FolderCycleProgress.NOT_STARTED)))
                .toList();
    }

    // 단건 조회(DEV-401) — 목록과 같은 요약 스키마, 진척도·회독 진척 집계는 이 폴더 범위로만.
    public FolderSummary summary(String memberId, String folderId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        FolderCycleProgress cycle = cycleProgressReader.progressOf(List.of(folderId))
                .getOrDefault(folderId, FolderCycleProgress.NOT_STARTED);
        return new FolderSummary(folder, progressReader.progressSum(folderId), cycle);
    }

    // 부분 수정: 포함된 필드만 반영한다. name·active 둘 다 없으면 400
    public QuizFolder update(String memberId, String folderId, String name, Boolean active) {
        if (name == null && active == null) {
            throw new IllegalArgumentException("name과 active 중 최소 하나는 포함해야 합니다.");
        }
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.requireNotGenerating();
        if (name != null) {
            folder.rename(name);
        }
        if (active != null) {
            if (active) {
                folder.activate();
            } else {
                folder.deactivate();
            }
        }
        folderRepository.save(folder);
        return folder;
    }

    @Transactional
    public void delete(String memberId, String folderId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.requireNotGenerating();
        folderRepository.delete(folder);
    }

    private QuizFolder loadOwnedFolder(String memberId, String folderId) {
        QuizFolder folder = folderRepository.findById(folderId)
                .orElseThrow(() -> new QuizFolderNotFoundException(folderId));
        if (!folder.isOwnedBy(memberId)) {
            throw new QuizFolderAccessDeniedException();
        }
        return folder;
    }
}
