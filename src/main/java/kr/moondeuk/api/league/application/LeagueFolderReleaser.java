package kr.moondeuk.api.league.application;

import java.time.Clock;
import kr.moondeuk.api.push.application.PushRescheduler;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// 리그 문제집을 개설자의 일반 문제집으로 돌려준다(리그 취소·시작 뒤 생성 완료, 리그 v3).
// 이때 처음으로 복습 카드를 만든다(즉시 due) — 생성 때 건너뛴 카드 초기화·즉시 푸시를 여기서 한다.
@Component
public class LeagueFolderReleaser {
    private final QuizFolderRepository folderRepository;
    private final ReviewCardService reviewCardService;
    private final PushRescheduler pushRescheduler;
    private final Clock clock;

    public LeagueFolderReleaser(QuizFolderRepository folderRepository, ReviewCardService reviewCardService,
                                PushRescheduler pushRescheduler, Clock clock) {
        this.folderRepository = folderRepository;
        this.reviewCardService = reviewCardService;
        this.pushRescheduler = pushRescheduler;
        this.clock = clock;
    }

    // 리그 문제집이 아니면(없음·이미 일반) 아무것도 하지 않는다 — 두 번 불려도 카드가 두 벌 생기지 않는다.
    @Transactional
    public void release(String folderId) {
        QuizFolder folder = folderRepository.findIncludingLeagueById(folderId).orElse(null);
        if (folder == null || !folder.isLeagueFolder()) {
            return;
        }
        folder.releaseFromLeague();
        folderRepository.save(folder);
        reviewCardService.initializeCards(folder.getQuizzes().stream().map(Quiz::getId).toList(), clock.instant());
        pushRescheduler.scheduleImmediate(folder.getMemberId());
    }
}
