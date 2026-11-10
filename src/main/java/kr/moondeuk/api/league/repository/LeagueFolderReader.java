package kr.moondeuk.api.league.repository;

import java.util.List;
import java.util.Optional;
import kr.moondeuk.api.review.quiz.domain.SourceType;

// 리그 폴더(운영 폴더·리그 문제집) 읽기 전용 접근. 소유자 검사를 하지 않는 유일한 경로이므로 리그 패키지 안에서만 쓴다.
// 리그 문제집(purpose = LEAGUE)도 읽는다 — 소유자 API 에서는 숨겨지는 폴더다(리그 v3).
public interface LeagueFolderReader {
    // 없는·소프트 삭제 폴더·null id(생성 중인 사용자 리그) → empty. 비활성 폴더는 active=false 로 돌려준다(판단은 호출부).
    Optional<LeagueFolder> find(String folderId);

    record LeagueFolder(String folderId, String name, boolean active, List<LeagueQuiz> activeQuizzes) {
        // 리그의 "전체 문제 수"(순위 분모·개설 최소 검증). 비활성 폴더는 0.
        public int quizCount() {
            return active ? activeQuizzes.size() : 0;
        }
    }

    record LeagueQuiz(String quizId, String question, String answer, List<String> choices,
                      String sourceName, SourceType sourceType) {
        // 서버 채점: 고른 보기 원문과 정답 보기 원문의 정확 일치. null(모르겠어요)·불일치 = 오답.
        public boolean isCorrect(String selectedChoice) {
            return selectedChoice != null && selectedChoice.equals(answer);
        }
    }
}
