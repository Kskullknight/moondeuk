package kr.moondeuk.api.review.generation.application.dto;

import java.util.List;

// 생성 요청의 폴더 하나: 이름(null/blank면 자동 명명)과 묶을 파일들
public record FolderPlan(String name, List<String> fileIds) {
}
