package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.support.AbstractPersistenceTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotionImagePersistenceTest extends AbstractPersistenceTest {

    @Autowired
    NotionImageRepositoryImpl notionImageRepository;

    @Autowired
    ContentRepositoryImpl contentRepository;

    String fileId;

    @BeforeEach
    void saveParentFile() {
        // notion_image는 file의 부속 기록 — FK 대상 부모 행을 먼저 만든다
        fileId = UUID.randomUUID().toString();
        contentRepository.save(Content.createFromNotion(
                fileId, "member-1", "페이지", FileType.MD, 42L, "https://s3/" + fileId + ".md", "page-1"));
    }

    NotionImage image(String fileId, int order, String objectKey) {
        return NotionImage.create(UUID.randomUUID().toString(), fileId, order, objectKey,
                "https://s3/" + objectKey, ImageType.PNG, 1024L, false);
    }

    @Nested
    class 저장과_조회 {

        @Test
        void 저장한_이미지를_순번_오름차순으로_조회한다() {
            // given — 일부러 순번 역순으로 저장한다: 정렬은 암묵이 아니라 쿼리 책임이다
            notionImageRepository.saveAll(List.of(
                    image(fileId, 2, "k/2.png"),
                    image(fileId, 0, "k/0.png"),
                    image(fileId, 1, "k/1.png")));

            // when
            List<NotionImage> found = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId);

            // then
            assertThat(found).extracting(NotionImage::getImageOrder).containsExactly(0, 1, 2);
            assertThat(found).extracting(NotionImage::getObjectKey)
                    .containsExactly("k/0.png", "k/1.png", "k/2.png");
        }

        @Test
        void 필드가_그대로_왕복된다() {
            // given — 축소본 표식(downscaled)까지 왕복돼야 한다
            NotionImage saved = NotionImage.create(UUID.randomUUID().toString(), fileId, 0,
                    "member-1/notion-image/page-1/0.png", "https://s3/member-1/notion-image/page-1/0.png",
                    ImageType.PNG, 1024L, true);
            notionImageRepository.saveAll(List.of(saved));

            // when
            NotionImage found = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId).get(0);

            // then
            assertThat(found.getId()).isEqualTo(saved.getId());
            assertThat(found.getFileId()).isEqualTo(fileId);
            assertThat(found.getObjectKey()).isEqualTo("member-1/notion-image/page-1/0.png");
            assertThat(found.getUrl()).isEqualTo(saved.getUrl());
            assertThat(found.getImageType()).isEqualTo(ImageType.PNG);
            assertThat(found.getImageSize()).isEqualTo(1024L);
            assertThat(found.isDownscaled()).isTrue();
            assertThat(found.getCreatedAt()).isNotNull();
        }
    }

    @Nested
    class 삭제 {

        @Test
        void 파일_ID로_지우면_그_파일의_이미지만_지워진다() {
            // given
            String otherFileId = UUID.randomUUID().toString();
            contentRepository.save(Content.createFromNotion(
                    otherFileId, "member-1", "다른 페이지", FileType.MD, 1L, "https://s3/other.md", "page-2"));
            notionImageRepository.saveAll(List.of(image(fileId, 0, "a/0.png"), image(otherFileId, 0, "b/0.png")));

            // when
            notionImageRepository.deleteByFileId(fileId);

            // then
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId)).isEmpty();
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(otherFileId)).hasSize(1);
        }

        @Test
        void 지운_뒤_같은_순번으로_다시_저장할_수_있다() {
            // given — 재업로드의 delete+saveAll 경로: 삭제가 삽입보다 먼저 실행돼야 유니크 제약을 통과한다
            notionImageRepository.saveAll(List.of(image(fileId, 0, "k/0.png")));

            // when
            notionImageRepository.deleteByFileId(fileId);
            notionImageRepository.saveAll(List.of(image(fileId, 0, "k/0.jpg")));

            // then
            List<NotionImage> found = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId);
            assertThat(found).hasSize(1);
            assertThat(found.get(0).getObjectKey()).isEqualTo("k/0.jpg");
        }
    }

    @Nested
    class 유니크_제약 {

        @Test
        void 같은_파일의_같은_순번을_중복_저장하면_유니크_제약_위반이_발생한다() {
            // given
            notionImageRepository.saveAll(List.of(image(fileId, 0, "k/0.png")));

            // when & then
            assertThatThrownBy(() -> {
                notionImageRepository.saveAll(List.of(image(fileId, 0, "k/dup.png")));
                flush();
            }).isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void 다른_파일이면_같은_순번이_공존한다() {
            // given
            String otherFileId = UUID.randomUUID().toString();
            contentRepository.save(Content.createFromNotion(
                    otherFileId, "member-2", "페이지", FileType.MD, 1L, "https://s3/o.md", "page-1"));

            // when
            notionImageRepository.saveAll(List.of(image(fileId, 0, "a/0.png"), image(otherFileId, 0, "b/0.png")));
            flush();

            // then
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId)).hasSize(1);
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(otherFileId)).hasSize(1);
        }
    }

    @Autowired
    NotionImageJpaRepository notionImageJpaRepository;

    // Spring Data 프록시를 거쳐야 하이버네이트 예외가 DataIntegrityViolationException으로 번역된다
    void flush() {
        notionImageJpaRepository.flush();
    }
}
