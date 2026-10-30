package kr.moondeuk.api.content.application;

import kr.moondeuk.api.content.application.dto.PresignedUpload;
import kr.moondeuk.api.content.application.dto.UploadedContent;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileSource;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.UploadLimitPolicy;
import kr.moondeuk.api.content.exception.EmptyUploadedFileException;
import kr.moondeuk.api.content.exception.FileSizeLimitExceededException;
import kr.moondeuk.api.content.exception.SourceConversionException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.S3.S3ObjectReader;
import kr.moondeuk.api.content.infrastructure.S3.S3UploadUrlIssuer;
import kr.moondeuk.api.content.infrastructure.office.OfficePdfRenderer;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.credit.application.CreditPricing;
import kr.moondeuk.api.review.generation.application.LlmInputTokenPolicy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

// 클라이언트가 S3에 직접 올리는 파일(MD/PDF/TXT/DOC/DOCX/PPT/PPTX)의 업로드 경로: presign 발급 → S3 PUT → complete 확정.
// DB 저장은 complete 시점에만 일어난다. 노션 페이지 업로드는 NotionUploadService가 맡는다.
// ppt·pptx는 complete에서 원본을 읽어 슬라이드 렌더링 PDF로 바꿔 저장하고 Content는 그 PDF를 가리킨다(DEV-475).
// complete는 저장한 파일의 LLM 입력 토큰을 재어 기록하고 크레딧으로 안내한다(DEV-645) — 생성 요청은 이 값으로만 과금한다.
@Slf4j
@Service
@RequiredArgsConstructor
public class FileUploadService {

    private static final Duration UPLOAD_URL_EXPIRY = Duration.ofMinutes(5);
    private static final String PDF_CONTENT_TYPE = "application/pdf";

    private final ContentRepository contentRepository;
    private final S3UploadUrlIssuer uploadUrlIssuer;
    private final UploadLimitPolicy uploadLimitPolicy;
    private final S3ObjectReader objectReader;
    private final S3ContentWriter contentWriter;
    private final OfficePdfRenderer slidePdfRenderer;
    private final MeterRegistry meterRegistry;
    private final LlmInputTokenPolicy tokenPolicy;
    private final CreditPricing pricing;

    // 클라이언트 직접 업로드용 프리사인드 PUT URL을 발급한다. 이 시점엔 DB에 저장하지 않는다.
    // fileSize는 필수 — 한도 초과 파일은 업로드 전에 거부한다.
    public PresignedUpload presignUpload(String memberId, String fileName, String contentType, Long fileSize) {
        FileType fileType = FileType.from(fileName);

        // 도메인 영역으로 넘기기
        if (fileSize == null || fileSize <= 0) {
            throw new IllegalArgumentException("fileSize는 1 이상의 필수 값입니다.");
        }

        if (uploadLimitPolicy.exceedsSourceSize(fileSize)) {
            log.warn("업로드 한도 초과 presign 거부: memberId={}, fileSize={}, limit={}",
                    memberId, fileSize, uploadLimitPolicy.getMaxSourceSizeBytes());
            throw new FileSizeLimitExceededException(fileSize, uploadLimitPolicy.getMaxSourceSizeBytes());
        }

        String baseName = fileName.substring(0, fileName.lastIndexOf('.'));

        String contentId = UUID.randomUUID().toString();
        String key = Content.generateKey(memberId, FileSource.FILE, contentId + "-" + baseName, fileType);

        String uploadUrl = uploadUrlIssuer.presignPut(key, contentType, fileSize, UPLOAD_URL_EXPIRY);

        return new PresignedUpload(contentId, uploadUrl, UPLOAD_URL_EXPIRY.toSeconds());
    }

    // 클라이언트가 S3에 올린 뒤 호출. S3에 실제로 있는지 확인하고 있으면 file 레코드를 생성한 뒤 토큰을 잰다.
    // 측정 실패(손상 파일 400·provider 장애 502)는 업로드 실패로 전파한다 — 토큰 없는 파일은 생성 요청에서 과금할 수 없다.
    public UploadedContent completeUpload(String memberId, String contentId, String fileName) {
        FileType fileType = FileType.from(fileName);
        String baseName = fileName.substring(0, fileName.lastIndexOf('.'));

        String key = Content.generateKey(memberId, FileSource.FILE, contentId + "-" + baseName, fileType);
        S3UploadUrlIssuer.UploadedObject uploaded = uploadUrlIssuer.verifyUploaded(key);

        if (uploaded.size() == 0) {
            log.warn("빈 파일 업로드 완료 요청 거부: memberId={}, contentId={}", memberId, contentId);
            deleteRejectedUpload(key);
            throw new EmptyUploadedFileException(fileName);
        }

        if (uploadLimitPolicy.exceedsSourceSize(uploaded.size())) {
            log.warn("업로드 한도 초과 complete 거부: memberId={}, contentId={}, size={}, limit={}",
                    memberId, contentId, uploaded.size(), uploadLimitPolicy.getMaxSourceSizeBytes());
            deleteRejectedUpload(key);
            throw new FileSizeLimitExceededException(uploaded.size(), uploadLimitPolicy.getMaxSourceSizeBytes());
        }

        Content saved = fileType.isSlideDeck()
                ? contentRepository.save(convertSlidesToPdf(memberId, contentId, fileName, fileType, key, baseName))
                : contentRepository.save(Content.create(contentId, memberId, fileName, fileType,
                        uploaded.size(), uploaded.url()));

        return new UploadedContent(saved, pricing.creditsFor(tokenPolicy.measure(saved)));
    }

    // ppt·pptx: 원본(검증 통과분)을 읽어 슬라이드 렌더링 PDF로 만들고 .pdf 키에 저장한다. 원본 객체는 남긴다.
    // 렌더링 실패·PDF 크기 초과는 파생물 없이 거부하며(원본 유지), 어느 쪽도 DB에 기록하지 않는다.
    // 소요시간은 outcome별 타이머(content.slide_render)로 남긴다 — 동기 처리 유지/비동기 전환 판단의 실측 근거(결정 6).
    private Content convertSlidesToPdf(String memberId, String contentId, String fileName, FileType fileType,
                                       String originalKey, String baseName) {
        Timer.Sample sample = Timer.start(meterRegistry);
        String outcome = "success";
        try {
            byte[] original = objectReader.read(originalKey);
            OfficePdfRenderer.RenderedPdf pdf;
            try {
                pdf = slidePdfRenderer.render(fileType, original);
            } catch (SourceConversionException e) {
                outcome = "conversion_failed";
                log.warn("슬라이드 변환 실패: memberId={}, contentId={}, fileType={}, reason={}",
                        memberId, contentId, fileType, e.reason(), e);
                throw new SourceConversionException(e, fileName);
            }
            long pdfSize = pdf.bytes().length;
            if (uploadLimitPolicy.exceedsSourceSize(pdfSize)) {
                outcome = "size_exceeded";
                log.warn("렌더링 PDF 한도 초과 complete 거부: memberId={}, contentId={}, pages={}, pdfSize={}, limit={}",
                        memberId, contentId, pdf.pageCount(), pdfSize, uploadLimitPolicy.getMaxSourceSizeBytes());
                throw new FileSizeLimitExceededException(pdfSize, uploadLimitPolicy.getMaxSourceSizeBytes());
            }
            String pdfKey = Content.generateKey(memberId, FileSource.FILE, contentId + "-" + baseName, FileType.PDF);
            String url = contentWriter.upload(pdfKey, pdf.bytes(), PDF_CONTENT_TYPE);
            log.info("슬라이드 렌더링 PDF 저장: memberId={}, contentId={}, fileType={}, pages={}, originalBytes={}, pdfBytes={}",
                    memberId, contentId, fileType, pdf.pageCount(), original.length, pdfSize);
            return Content.create(contentId, memberId, fileName, fileType.storedAs(), pdfSize, url);
        } catch (RuntimeException e) {
            if (outcome.equals("success")) {
                outcome = "error";
            }
            throw e;
        } finally {
            sample.stop(Timer.builder("content.slide_render")
                    .description("ppt·pptx 업로드 완료 시 슬라이드 렌더링 PDF 변환 소요시간")
                    .tag("fileType", fileType.name())
                    .tag("outcome", outcome)
                    .register(meterRegistry));
        }
    }

    // 거부된 객체 정리는 부수 작업 — 실패해도 검증 결과(400)를 가리지 않는다.
    private void deleteRejectedUpload(String key) {
        try {
            uploadUrlIssuer.deleteUploaded(key);
        } catch (RuntimeException e) {
            log.warn("거부된 업로드 객체 삭제 실패: key={}", key, e);
        }
    }
}
