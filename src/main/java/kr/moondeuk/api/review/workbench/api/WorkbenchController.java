package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.workbench.api.dto.StartWorkbenchRunRequest;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchFilesResponse;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunResponse;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunStartedResponse;
import kr.moondeuk.api.review.workbench.application.WorkbenchRunService;
import kr.moondeuk.api.review.workbench.application.WorkbenchTranscriptService;
import kr.moondeuk.api.shared.config.DevApi;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import kr.moondeuk.api.review.workbench.domain.RunSlot;
import org.springframework.web.bind.annotation.PathVariable;

import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@DevApi
@RequestMapping("/api/dev/workbench")
@RequiredArgsConstructor
public class WorkbenchController implements WorkbenchApi {

    private final WorkbenchRunService workbenchRunService;
    private final WorkbenchTranscriptService workbenchTranscriptService;
    private final ContentRepository contentRepository;

    @Override
    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public WorkbenchRunStartedResponse start(@AuthenticationPrincipal Jwt jwt,
                                             @RequestBody StartWorkbenchRunRequest request) {
        if (request.slots() != null && !request.slots().isEmpty()) {
            List<RunSlot> slots = request.slots().stream()
                    .map(slot -> new RunSlot(slot.pipeline(), slot.pipeline(), slot.options()))
                    .toList();
            return WorkbenchRunStartedResponse.from(workbenchRunService.startSlots(jwt.getSubject(), request.fileId(),
                    request.summaryModelId(), request.generationModelId(), request.totalBudget(), request.split(),
                    request.label(), slots, request.transcribeModelId()));
        }
        return WorkbenchRunStartedResponse.from(workbenchRunService.start(jwt.getSubject(), request.fileId(),
                request.pipelines(), request.summaryModelId(), request.generationModelId(), request.totalBudget(),
                request.options(), request.split(), request.label()));
    }

    @Override
    @PutMapping("/runs/{runId}/grades")
    public WorkbenchRunResponse grade(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId,
                                      @RequestBody java.util.Map<String, java.util.Map<String, String>> grades) {
        return WorkbenchRunResponse.from(workbenchRunService.grade(jwt.getSubject(), runId, grades));
    }

    @Override
    @PostMapping("/runs/{runId}/costs")
    public WorkbenchRunResponse loadCosts(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return WorkbenchRunResponse.from(workbenchRunService.loadCosts(jwt.getSubject(), runId));
    }

    @Override
    @GetMapping("/files")
    public WorkbenchFilesResponse files(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(required = false) FileType fileType) {
        FileType type = fileType == null ? FileType.MD : fileType;
        return WorkbenchFilesResponse.from(contentRepository.findAllByMemberIdAndFileType(jwt.getSubject(), type));
    }

    @Override
    @PostMapping("/files/{fileId}/transcript-markdown")
    public WorkbenchFilesResponse.FileItem saveTranscriptAsMarkdown(@AuthenticationPrincipal Jwt jwt,
                                                                   @PathVariable String fileId,
                                                                   @RequestParam(required = false) String transcribeModelId) {
        return WorkbenchFilesResponse.FileItem.from(
                workbenchTranscriptService.saveAsMarkdown(jwt.getSubject(), fileId, transcribeModelId));
    }

    @Override
    @GetMapping("/runs/{runId}")
    public WorkbenchRunResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable String runId) {
        return WorkbenchRunResponse.from(workbenchRunService.get(jwt.getSubject(), runId));
    }
}
