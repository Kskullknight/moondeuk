package kr.moondeuk.api.review.generation.application.dto;

import kr.moondeuk.api.review.generation.domain.GenerationSource;

import java.util.List;

// 생성 요청의 폴더 하나: 이름(null/blank면 자동 명명), 묶을 파일들, 클라이언트가 선언한 업로드 출처(DEV-571).
public record FolderPlan(String name, List<String> fileIds, GenerationSource source) {

    // 출처 미지정(구버전 클라·테스트)은 FILE.
    public FolderPlan(String name, List<String> fileIds) {
        this(name, fileIds, GenerationSource.FILE);
    }
}
