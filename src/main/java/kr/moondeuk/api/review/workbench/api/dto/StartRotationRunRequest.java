package kr.moondeuk.api.review.workbench.api.dto;

import java.util.List;

import kr.moondeuk.api.review.workbench.application.rotation.RotationRunService.StartRotationRun;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationMethod;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationOptions;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationOptions.RotationMode;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationPrompts;

// 회전 판정 시작 요청 — options·model·prompts 의 빈 항목은 기본값(GET /api/dev/rotation/defaults). 범위 위반은 400
public record StartRotationRunRequest(String fileId, String label, Options options, String model, Prompts prompts) {

    public record Options(RotationMode mode, Integer pageFrom, Integer pageTo, Integer baseRotation,
                          Integer longEdgePx, String detail, List<RotationMethod> methods, Double threshold) {
    }

    public record Prompts(String absolutePrompt, String absoluteInstructions, String comparePrompt,
                          String compareInstructions) {
    }

    public StartRotationRun toCommand() {
        RotationOptions resolved = options == null ? RotationOptions.defaults()
                : RotationOptions.of(options.mode(), options.pageFrom(), options.pageTo(), options.baseRotation(),
                        options.longEdgePx(), options.detail(), options.methods(), options.threshold());
        RotationPrompts resolvedPrompts = prompts == null ? null
                : new RotationPrompts(prompts.absolutePrompt(), prompts.absoluteInstructions(), prompts.comparePrompt(),
                        prompts.compareInstructions());
        return new StartRotationRun(fileId, label, resolved, model, resolvedPrompts);
    }
}
