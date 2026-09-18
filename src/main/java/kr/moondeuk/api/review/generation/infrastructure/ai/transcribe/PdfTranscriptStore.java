package kr.moondeuk.api.review.generation.infrastructure.ai.transcribe;

import java.util.Optional;

// PDF 텍스트 변환 결과 캐시 포트(DEV-422) — 프로필(페이지 창·모델·파일 크기)별로 저장·조회한다.
public interface PdfTranscriptStore {

    Optional<PdfTranscript> load(String memberId, String contentId, String profile);

    void save(String memberId, String contentId, String profile, PdfTranscript transcript);
}
