package kr.moondeuk.api.league.application.dto;

import java.util.List;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueQuiz;

// 남은 문제(리그 v2): 폴더 활성 문항 중 아직 안 푼 것(폴더 순서) + 내 진행. RUNNING 이 아니면 quizzes 는 비어 있고 진행 수치만 남는다.
public record LeagueRemaining(String leagueId, String leagueTitle, int totalQuizzes, long solvedCount, long correctCount,
                              long totalElapsedMs, List<LeagueQuiz> quizzes) {
}
