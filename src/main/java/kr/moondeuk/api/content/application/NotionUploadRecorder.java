package kr.moondeuk.api.content.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.content.infrastructure.notion.NotionImageRelocator.RelocatedImage;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

// 노션 업로드의 영속화 단위. NotionUploadService에서 분리한 이유:
//  - S3 IO를 트랜잭션 밖에 두어 커넥션을 오래 붙들지 않는다
//  - 같은 클래스 내 self-invocation은 @Transactional 프록시를 타지 않는다
// content 업서트와 notion_image 교체(delete+saveAll)가 한 트랜잭션 — saveAll이 실패하면 이전 행도 살아남는다.
@Component
@RequiredArgsConstructor
public class NotionUploadRecorder {

    private final ContentRepository contentRepository;
    private final NotionImageRepository notionImageRepository;

    // staleKeys: 이전 이미지 키 - 새 이미지 키 차집합. 커밋 후 best-effort로 S3에서 지울 고아 후보다.
    public record NotionUploadRecord(Content content, List<String> staleKeys) {
    }

    @Transactional
    public NotionUploadRecord record(String memberId, String notionPageId, String title,
                                     long markdownSize, String markdownUrl, List<RelocatedImage> images) {
        Content content = contentRepository.findByMemberIdAndNotionPageId(memberId, notionPageId)
                .map(existing -> {
                    existing.refreshContent(markdownSize, markdownUrl);
                    return contentRepository.save(existing);
                })
                .orElseGet(() -> contentRepository.save(Content.createFromNotion(
                        UUID.randomUUID().toString(), memberId, title, FileType.MD,
                        markdownSize, markdownUrl, notionPageId)));

        Set<String> newKeys = images.stream().map(RelocatedImage::objectKey).collect(Collectors.toSet());
        List<String> staleKeys = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(content.getId()).stream()
                .map(NotionImage::getObjectKey)
                .filter(key -> !newKeys.contains(key))
                .toList();

        notionImageRepository.deleteByFileId(content.getId());
        notionImageRepository.saveAll(images.stream()
                .map(image -> NotionImage.create(UUID.randomUUID().toString(), content.getId(),
                        image.order(), image.objectKey(), image.url(), image.type(), image.size(),
                        image.downscaled()))
                .toList());

        return new NotionUploadRecord(content, staleKeys);
    }
}
