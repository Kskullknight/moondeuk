package kr.moondeuk.api.league.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record AnswerLeagueQuizRequest(
        @Schema(description = "고른 보기 원문. null = 모르겠어요·시간 초과·이탈(오답)", example = "서울") String selectedChoice,
        @Schema(description = "앱이 측정한 풀이 시간(ms, 문제 표시 → 보기 선택). null·0 미만은 400 LEAGUE_INVALID_ELAPSED, "
                + "10000(제한 시간) 초과는 10000 으로 저장하고 정답 보기여도 오답", example = "4200") Long elapsedMs) {
}
