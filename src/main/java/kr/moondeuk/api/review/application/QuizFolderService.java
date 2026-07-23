package kr.moondeuk.api.review.application;

import kr.moondeuk.api.review.domain.QuizFolder;
import kr.moondeuk.api.review.exception.QuizFolderAccessDeniedException;
import kr.moondeuk.api.review.exception.QuizFolderNotFoundException;
import kr.moondeuk.api.review.repository.QuizFolderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QuizFolderService {

    private final QuizFolderRepository folderRepository;

    public QuizFolder rename(String memberId, String folderId, String name) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
        folder.rename(name);
        folderRepository.save(folder);
        return folder;
    }

    public void delete(String memberId, String folderId) {
        QuizFolder folder = loadOwnedFolder(memberId, folderId);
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
