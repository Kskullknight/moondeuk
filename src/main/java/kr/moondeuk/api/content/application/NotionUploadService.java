package kr.moondeuk.api.content.application;

import kr.moondeuk.api.connection.application.NotionPageContentReader;
import kr.moondeuk.api.content.application.dto.UploadedContent;
import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileSource;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.UploadLimitPolicy;
import kr.moondeuk.api.content.exception.EmptyNotionPageException;
import kr.moondeuk.api.content.exception.NotionPageSizeLimitExceededException;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.infrastructure.notion.NotionImageRelocator;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.credit.application.CreditPricing;
import kr.moondeuk.api.review.generation.application.LlmInputTokenPolicy;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;

// 노션 페이지 마크다운을 서버가 가져와 S3에 저장하고 file 레코드로 추적한다.
// review는 여기서 만든 fileId를 소비해 문제를 생성한다(업로드 책임은 content 소유).
// 클라이언트 직접 업로드(presign/complete)는 FileUploadService가 맡는다.
// 가져온 페이지의 LLM 입력 토큰을 재어 기록하고 크레딧으로 안내한다(DEV-645) — 생성 요청은 이 값으로만 과금한다.
@Slf4j
@Service
@RequiredArgsConstructor
public class NotionUploadService {

    private static final String MARKDOWN_CONTENT_TYPE = "text/markdown";

    private final ContentRepository contentRepository;
    private final S3ContentWriter s3ContentWriter;
    private final NotionPageContentReader notionPageContentReader;
    private final PostHogAnalytics analytics;
    private final UploadLimitPolicy uploadLimitPolicy;
    private final NotionImageRelocator notionImageRelocator;
    private final NotionUploadRecorder notionUploadRecorder;
    private final LlmInputTokenPolicy tokenPolicy;
    private final CreditPricing pricing;

    // 노션 페이지를 서버가 직접 fetch해 마크다운으로 S3에 저장한다.
    // 이미 올린 페이지면 같은 키에 덮어쓰고 기존 file 레코드를 갱신한다(페이지당 객체·레코드 1개 유지).
    // 토큰은 기록 뒤에 잰다 — 이미지 토큰을 세려면 notion_image 행이 있어야 한다. 측정이 실패하면 가져오기 실패로
    // 전파하고 레코드는 토큰 없이 남는다(재가져오기가 다시 잰다 — 그전 생성 요청은 409).
    public UploadedContent uploadNotionPage(String memberId, String connectionId, String notionPageId) {
        // TODO: 노션 페이지가 서버의 힙에 저장됨
        try {
            NotionPageContentReader.NotionPageContent page = notionPageContentReader.fetchPageMarkdown(memberId, connectionId, notionPageId);

            // 이미지 이관을 빈 문서·크기 검증보다 먼저 — 치환된 본문 기준으로 판정해야 한다.
            // 노션 이미지 URL은 1시간 만료라, 옮기지 못하면 업로드 전체가 실패한다(부분 성공 없음).
            NotionImageRelocator.RelocatedMarkdown relocated =
                    notionImageRelocator.relocate(memberId, notionPageId, page.markdown());

            if (new NotionPageContentReader.NotionPageContent(page.title(), relocated.markdown()).hasNoContent()) {
                log.warn("노션 페이지 콘텐츠 없음: memberId={}, pageId={}", memberId, notionPageId);
                throw new EmptyNotionPageException(notionPageId);
            }

            long size = relocated.markdown().getBytes(StandardCharsets.UTF_8).length;

            if (uploadLimitPolicy.exceedsSourceSize(size)) {
                log.warn("노션 페이지 크기 한도 초과: memberId={}, pageId={}, size={}, limit={}",
                        memberId, notionPageId, size, uploadLimitPolicy.getMaxSourceSizeBytes());
                throw new NotionPageSizeLimitExceededException(size, uploadLimitPolicy.getMaxSourceSizeBytes());
            }

            // 키는 페이지 ID 기반이라 항상 동일 — 같은 키에 putObject하면 S3가 덮어쓴다.
            // S3 IO는 트랜잭션(recorder) 밖 — 여기서 죽으면 객체만 남지만 키가 결정적이라 재시도가 덮어쓴다.
            String key = Content.generateKey(memberId, FileSource.NOTION, notionPageId, FileType.MD);
            String url = s3ContentWriter.upload(key, relocated.markdown(), MARKDOWN_CONTENT_TYPE);

            NotionUploadRecorder.NotionUploadRecord recorded;
            try {
                recorded = notionUploadRecorder.record(memberId, notionPageId, page.title(), size, url,
                        relocated.images());
            } catch (DataIntegrityViolationException e) {
                // 동시 중복 요청의 승자가 먼저 저장함 — 그 레코드를 반환해 멱등하게 응답한다.
                // 승자의 이미지 행·객체는 건드리지 않는다(고아는 다음 업로드에서 다시 정리된다).
                Content existing = contentRepository.findByMemberIdAndNotionPageId(memberId, notionPageId)
                        .orElseThrow(() -> e);
                UploadedContent uploaded = measured(existing);
                analytics.notionImportCompleted(memberId);
                return uploaded;
            }

            deleteStaleImages(recorded.staleKeys());
            UploadedContent uploaded = measured(recorded.content());
            analytics.notionImportCompleted(memberId);
            return uploaded;
        } catch (RuntimeException e) {
            analytics.notionImportFailed(memberId, NotionImportFailureReason.of(e));
            throw e;
        }
    }

    private UploadedContent measured(Content content) {
        return new UploadedContent(content, pricing.creditsFor(tokenPolicy.measure(content)));
    }

    // 커밋 후 best-effort 정리 — 실패는 warn만 남긴다. 고아는 다음 업로드에서 차집합으로 다시 잡힌다.
    private void deleteStaleImages(List<String> staleKeys) {
        for (String staleKey : staleKeys) {
            try {
                s3ContentWriter.delete(staleKey);
            } catch (RuntimeException e) {
                log.warn("고아 이미지 객체 삭제 실패(다음 업로드에서 재정리): key={}", staleKey, e);
            }
        }
    }
}
