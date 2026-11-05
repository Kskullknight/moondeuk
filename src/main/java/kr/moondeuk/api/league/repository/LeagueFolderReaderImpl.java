package kr.moondeuk.api.league.repository;

import java.util.Optional;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class LeagueFolderReaderImpl implements LeagueFolderReader {
    private final QuizFolderRepository quizFolderRepository;

    public LeagueFolderReaderImpl(QuizFolderRepository quizFolderRepository) {
        this.quizFolderRepository = quizFolderRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LeagueFolder> find(String folderId) {
        return quizFolderRepository.findIncludingLeagueById(folderId).map(LeagueFolderReaderImpl::toLeagueFolder);
    }

    private static LeagueFolder toLeagueFolder(QuizFolder folder) {
        return new LeagueFolder(folder.getId(), folder.getName(), folder.isActive(),
                folder.getQuizzes().stream()
                        .filter(Quiz::isActive)
                        .map(q -> new LeagueQuiz(q.getId(), q.getQuestion(), q.getAnswer(), q.getChoices(),
                                q.getSourceName(), q.getSourceType()))
                        .toList());
    }
}
