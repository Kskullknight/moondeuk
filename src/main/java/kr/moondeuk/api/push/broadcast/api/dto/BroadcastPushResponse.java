package kr.moondeuk.api.push.broadcast.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** dryRun 은 {targetCount}만, 실발송은 {targetCount, sentCount, skippedCount}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BroadcastPushResponse(int targetCount, Integer sentCount, Integer skippedCount) {

    public static BroadcastPushResponse dryRun(int targetCount) {
        return new BroadcastPushResponse(targetCount, null, null);
    }

    public static BroadcastPushResponse of(int targetCount, int sentCount, int skippedCount) {
        return new BroadcastPushResponse(targetCount, sentCount, skippedCount);
    }
}
