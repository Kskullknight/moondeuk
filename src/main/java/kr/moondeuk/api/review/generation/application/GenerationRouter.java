package kr.moondeuk.api.review.generation.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;

// 생성 경로 선택(DEV-422): app.review.generation.pipeline 이 v4 면 전부 통째(WHOLE_FILE), cluster 면 확장자별 분할 경로.
// 설정값 "v4" 는 infra tfvars 와 맞물린 외부 계약이라 그대로 두고, 코드 안의 경로 이름만 WHOLE_FILE 로 부른다.
// doc·docx 는 이미지 처리가 정해지기 전까지 통째 유지. 값은 기동 시점에 검증한다(오타로 조용히 v4 가 되지 않게).
// pdf·ppt·pptx 는 텍스트 변환 기능(transcribe.enabled)이 켜져 있으면 PDF_TRANSCRIBE, 꺼져 있으면 기존 PDF_SLICES로 보낸다 —
// 텍스트 변환 모델 장애·비용 문제로 되돌릴 때 배포 없이 프로퍼티만 끄면 되게 하기 위함.
@Component
public class GenerationRouter {

    private final boolean cluster;
    private final boolean transcribe;

    public GenerationRouter(@Value("${app.review.generation.pipeline}") String pipeline,
                            @Value("${app.review.generation.pdf.transcribe.enabled}") boolean transcribe) {
        switch (pipeline) {
            case "v4" -> this.cluster = false;
            case "cluster" -> this.cluster = true;
            default -> throw new IllegalArgumentException(
                    "app.review.generation.pipeline은 v4 또는 cluster 여야 합니다: " + pipeline);
        }
        this.transcribe = transcribe;
    }

    public GenerationRoute route(Content content) {
        if (!cluster) {
            return GenerationRoute.WHOLE_FILE;
        }
        return switch (content.getFileType()) {
            case MD, TXT -> GenerationRoute.CLUSTER;
            case PDF, PPT, PPTX -> transcribe ? GenerationRoute.PDF_TRANSCRIBE : GenerationRoute.PDF_SLICES;
            case DOC, DOCX -> GenerationRoute.WHOLE_FILE;
        };
    }
}
