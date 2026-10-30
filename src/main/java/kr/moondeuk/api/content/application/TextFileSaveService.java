package kr.moondeuk.api.content.application;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.springframework.stereotype.Service;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileSource;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.infrastructure.S3.S3ContentWriter;
import kr.moondeuk.api.content.repository.ContentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 서버가 만든 텍스트(워크벤치의 PDF 전사 결과 등)를 회원의 마크다운 파일로 저장한다 — 업로드 책임은 content 소유(NotionUploadService 와 같은 규약).
// 같은 이름의 마크다운이 이미 있으면 S3 키가 같아 객체를 덮어쓰고 레코드를 갱신한다(이름당 1개). 클라이언트 직접 업로드는 FileUploadService.
@Slf4j
@Service
@RequiredArgsConstructor
public class TextFileSaveService {

    private static final String MARKDOWN_CONTENT_TYPE = "text/markdown";

    private final ContentRepository contentRepository;
    private final S3ContentWriter s3ContentWriter;

    // baseName: 확장자 없는 파일 이름. 저장 이름은 "<baseName>.md"
    public Content saveMarkdown(String memberId, String baseName, String markdown) {
        long size = markdown.getBytes(StandardCharsets.UTF_8).length;
        String key = Content.generateKey(memberId, FileSource.FILE, baseName, FileType.MD);
        String url = s3ContentWriter.upload(key, markdown, MARKDOWN_CONTENT_TYPE);
        // 저장된 이름은 NFC 라 비교용 이름도 NFC 로 맞춘다 — 안 맞추면 NFD baseName 마다 새 행이 생긴다(DEV-674)
        String name = Content.toNfc(baseName) + "." + FileType.MD.extension();
        Content saved = contentRepository.findAllByMemberIdAndFileType(memberId, FileType.MD).stream()
                .filter(existing -> name.equals(existing.getName()))
                .findFirst()
                .map(existing -> {
                    existing.refreshContent(size, url);
                    return contentRepository.save(existing);
                })
                .orElseGet(() -> contentRepository.save(Content.create(UUID.randomUUID().toString(), memberId, name,
                        FileType.MD, size, url)));
        log.info("서버 생성 마크다운 저장 [memberId={}, fileId={}, name={}, bytes={}]", memberId, saved.getId(), saved.getName(),
                size);
        return saved;
    }
}
