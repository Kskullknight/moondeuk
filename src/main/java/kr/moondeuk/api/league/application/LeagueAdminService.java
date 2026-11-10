package kr.moondeuk.api.league.application;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import kr.moondeuk.api.league.domain.League;
import kr.moondeuk.api.league.domain.LeagueStatus;
import kr.moondeuk.api.league.exception.LeagueAlreadyStartedException;
import kr.moondeuk.api.league.exception.LeagueFolderTooSmallException;
import kr.moondeuk.api.league.exception.LeagueNotFoundException;
import kr.moondeuk.api.league.repository.LeagueFolderReader;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueFolder;
import kr.moondeuk.api.league.repository.LeagueRepository;
import kr.moondeuk.api.review.quiz.exception.QuizFolderNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 운영진 리그 관리(리그 v2): 개설·목록·삭제. 인가(allowlist)는 컨트롤러의 AdminGuard 가 맡는다.
@Service
public class LeagueAdminService {
    private final LeagueRepository leagueRepository;
    private final LeagueFolderReader folderReader;
    private final Clock clock;

    public LeagueAdminService(LeagueRepository leagueRepository, LeagueFolderReader folderReader, Clock clock) {
        this.leagueRepository = leagueRepository;
        this.folderReader = folderReader;
        this.clock = clock;
    }

    // 폴더 없음 → 404(QuizFolderNotFoundException, 기존 매핑). 활성 문항이 최소 수(League.MIN_QUIZ_COUNT) 미만이면 400(비활성 폴더는 0개).
    @Transactional
    public League create(String adminMemberId, String title, String folderId, LocalDate startDate, LocalDate endDate) {
        LeagueFolder folder = folderReader.find(folderId).orElseThrow(() -> new QuizFolderNotFoundException(folderId));
        League league = League.create(title, folderId, adminMemberId, startDate, endDate, clock.instant());
        int actual = folder.quizCount();
        if (actual < League.MIN_QUIZ_COUNT) {
            throw new LeagueFolderTooSmallException(League.MIN_QUIZ_COUNT, actual);
        }
        return leagueRepository.save(league);
    }

    @Transactional(readOnly = true)
    public List<League> list() {
        return leagueRepository.findAllOrderByCreatedAtDesc();
    }

    // 시작 전(UPCOMING)만 삭제. 참가자·풀이 기록 함께 삭제(리포지토리 책임).
    @Transactional
    public void delete(String leagueId) {
        League league = find(leagueId);
        if (league.statusAt(clock.instant()) != LeagueStatus.UPCOMING) {
            throw new LeagueAlreadyStartedException(leagueId);
        }
        leagueRepository.delete(leagueId);
    }

    private League find(String leagueId) {
        return leagueRepository.findById(leagueId).orElseThrow(() -> new LeagueNotFoundException(leagueId));
    }
}
