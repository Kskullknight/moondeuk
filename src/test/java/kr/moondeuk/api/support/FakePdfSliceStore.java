package kr.moondeuk.api.support;

import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceArtifact;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.pdf.PdfSliceStore;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 실 S3 업로드 금지 — 프로덕션 키 규칙을 그대로 흉내 내고 바이트를 보관해 재로드 검증에 쓴다.
public class FakePdfSliceStore implements PdfSliceStore {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final Map<String, List<PdfSliceArtifact>> manifests = new ConcurrentHashMap<>();

    @Override
    public String storeSlice(String memberId, String previewId, int sliceIndex, byte[] pdfBytes) {
        String key = "member/%s/chunkingfile/%s/slice-%d.pdf".formatted(memberId, previewId, sliceIndex);
        objects.put(key, pdfBytes.clone());
        return key;
    }

    @Override
    public void storeManifest(String memberId, String previewId, List<PdfSliceArtifact> slices) {
        manifests.put("member/%s/chunkingfile/%s/manifest.json".formatted(memberId, previewId),
                List.copyOf(slices));
    }

    @Override
    public String urlOf(String s3Key) {
        return "https://test-bucket.s3.us-east-1.amazonaws.com/" + s3Key;
    }

    public byte[] sliceBytes(String key) {
        return objects.get(key);
    }

    public List<PdfSliceArtifact> manifestOf(String memberId, String previewId) {
        return manifests.get("member/%s/chunkingfile/%s/manifest.json".formatted(memberId, previewId));
    }
}
