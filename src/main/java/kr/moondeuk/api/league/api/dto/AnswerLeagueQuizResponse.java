package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.league.application.LeagueAnswerService.AnswerResult;

public record AnswerLeagueQuizResponse(
        @Schema(description = "서버 채점 결과") boolean correct,
        @Schema(description = "정답 보기 원문") String answer,
        @Schema(description = "이 리그에서 내가 푼 수(이번 문항 포함)") long solvedCount,
        @Schema(description = "이 리그에서 내가 맞힌 수") long correctCount,
        @Schema(description = "이 리그에서 내 총 풀이 시간(ms)") long totalElapsedMs) {
    public static AnswerLeagueQuizResponse from(AnswerResult r) {
        return new AnswerLeagueQuizResponse(r.correct(), r.answer(), r.progress().solved(), r.progress().correct(),
                r.progress().totalElapsedMs());
    }
}
