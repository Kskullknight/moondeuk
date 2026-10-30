package kr.moondeuk.api.review.workbench.api;

import kr.moondeuk.api.review.workbench.api.dto.RegenFolderResponse;
import kr.moondeuk.api.review.workbench.application.RegenerationWorkbenchService;
import kr.moondeuk.api.shared.config.DevApi;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 재생성 워크벤치 API — 개발자용(/api/dev/workbench/regen, app.dev-api.enabled 게이트). 오류는 공통 핸들러 매핑을 그대로 쓴다
@RestController
@DevApi
@RequestMapping("/api/dev/workbench/regen")
@RequiredArgsConstructor
public class RegenerationWorkbenchController implements RegenerationWorkbenchApi {

	private final RegenerationWorkbenchService regenerationWorkbenchService;

	@Override
	@GetMapping("/folders/{folderId}")
	public RegenFolderResponse folder(@AuthenticationPrincipal Jwt jwt, @PathVariable String folderId) {
		return regenerationWorkbenchService.folder(jwt.getSubject(), folderId);
	}
}
