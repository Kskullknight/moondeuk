package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import kr.moondeuk.api.league.application.dto.LeagueRemaining;
import kr.moondeuk.api.league.repository.LeagueFolderReader.LeagueQuiz;
import kr.moondeuk.api.review.quiz.domain.SourceType;

@Schema(description = "남은 문제 — 리그 폴더 문항 중 아직 안 푼 것(폴더 순서, 정답 미포함) + 내 진행. 앱은 리그 세션에 들어갈 때 1회 받아 "
        + "연속으로 풀고, 정답은 채점 응답에서만 받는다. RUNNING 이 아니면 quizzes 는 빈 배열(200).")
public record LeagueRemainingQuizzesResponse(
        String leagueId,
        String leagueTitle,
        @Schema(description = "폴더 전체 문제 수(순위 분모)") int totalQuizzes,
        @Schema(description = "내가 푼 수") long solvedCount,
        @Schema(description = "내가 맞힌 수") long correctCount,
        @Schema(description = "내 총 풀이 시간(ms, 문항당 10000 상한 클램프 합)") long totalElapsedMs,
        List<Quiz> quizzes) {
    // FolderQueueResponse.Quiz 와 같은 필드명(앱 매퍼 재사용). dueAt·gradedCount·sourceFileId·example 은 없다 — 항상 객관식.
    // answer 도 없다: 응답을 가로채 정답을 미리 아는 치팅을 막기 위해 정답은 채점 응답(AnswerLeagueQuizResponse.answer)에서만 준다.
    public record Quiz(String quizId, String question, List<String> choices, String sourceName, SourceType sourceType) {
        static Quiz from(LeagueQuiz q) {
            return new Quiz(q.quizId(), q.question(), q.choices(), q.sourceName(), q.sourceType());
        }
    }

    public static LeagueRemainingQuizzesResponse from(LeagueRemaining r) {
        return new LeagueRemainingQuizzesResponse(r.leagueId(), r.leagueTitle(), r.totalQuizzes(), r.solvedCount(),
                r.correctCount(), r.totalElapsedMs(), r.quizzes().stream().map(Quiz::from).toList());
    }
}
