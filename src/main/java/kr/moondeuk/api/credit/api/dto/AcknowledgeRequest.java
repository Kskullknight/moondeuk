package kr.moondeuk.api.credit.api.dto;

import java.util.List;

public record AcknowledgeRequest(List<Long> ids) {
    public AcknowledgeRequest {
        ids = ids == null ? List.of() : List.copyOf(ids);
    }
}
