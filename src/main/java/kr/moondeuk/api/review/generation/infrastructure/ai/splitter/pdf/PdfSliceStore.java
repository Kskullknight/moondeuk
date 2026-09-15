package kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf;

import java.util.List;

// PAGE_PDF 파생물 저장소 — 슬라이스는 확정 즉시 저장하고 바이트를 해제한다(전량 메모리 보관 금지).
// 프로덕션 구현은 S3(member/{memberId}/chunkingfile/{previewId}/, TTL 태그), 테스트 fake는 바이트를 보관해
// 재로드 검증에 쓴다. 후속 퀴즈 생성은 manifest를 읽어 재분할 없이 슬라이스를 재사용한다.
public interface PdfSliceStore {

    // 저장된 객체 key를 반환한다 (예: member/{memberId}/chunkingfile/{previewId}/slice-{n}.pdf, n은 1-based)
    String storeSlice(String memberId, String previewId, int sliceIndex, byte[] pdfBytes);

    // 확정된 슬라이스 목록을 manifest.json으로 기록한다 — 직렬화 형식은 구현이 정한다
    void storeManifest(String memberId, String previewId, List<PdfSliceArtifact> slices);

    // 저장된 슬라이스를 생성 경로가 S3ContentReader.download(url) 로 읽을 수 있는 URL — 콘텐츠 url 과 같은 형식
    String urlOf(String s3Key);
}
