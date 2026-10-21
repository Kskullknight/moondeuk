package kr.moondeuk.api.review.workbench.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import kr.moondeuk.api.review.workbench.api.dto.StagedRunStartedResponse;
import kr.moondeuk.api.review.workbench.api.dto.StartTrackCompareRequest;
import kr.moondeuk.api.review.workbench.api.dto.TrackCompareRunListItem;
import kr.moondeuk.api.review.workbench.api.dto.TrackCompareRunResponse;
import kr.moondeuk.api.review.workbench.application.staged.TrackCompareService;
import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;
import kr.moondeuk.api.shared.config.DevApi;

@RestController
@DevApi
@RequestMapping("/api/dev/track-compare")
public class TrackCompareController implements TrackCompareApi {

    private final TrackCompareService service;

    public TrackCompareController(TrackCompareService service) {
        this.service = service;
    }

    @Override
    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public StagedRunStartedResponse start(@AuthenticationPrincipal Jwt jwt,
                                          @RequestBody StartTrackCompareRequest request) {
        TrackCompareRun run = service.start(jwt.getSubject(), request.toCommand());
        return new StagedRunStartedResponse(run.runId(), run.status().name());
    }

    @Override
    @GetMapping("/runs/{runId}")
    public TrackCompareRunResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return TrackCompareRunResponse.from(service.get(jwt.getSubject(), runId));
    }

    @Override
    @GetMapping("/runs")
    public List<TrackCompareRunListItem> list(@AuthenticationPrincipal Jwt jwt) {
        return service.list(jwt.getSubject()).stream().map(TrackCompareRunListItem::from).toList();
    }
}
