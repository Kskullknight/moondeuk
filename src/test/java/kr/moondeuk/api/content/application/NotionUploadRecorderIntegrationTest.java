package kr.moondeuk.api.content.application;

import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.content.infrastructure.notion.NotionImageRelocator.RelocatedImage;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.support.AbstractApiIntegrationTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 실제 트랜잭션 경계에서의 원자성 검증 — @DataJpaTest는 테스트 자체가 트랜잭션이라
// 커밋/롤백을 관찰할 수 없으므로 풀 컨텍스트(비트랜잭션 테스트)에서 검증한다.
class NotionUploadRecorderIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    NotionUploadRecorder notionUploadRecorder;

    @Autowired
    NotionImageRepository notionImageRepository;

    RelocatedImage relocated(int order, String objectKey) {
        return new RelocatedImage(order, objectKey, "https://s3/" + objectKey, ImageType.PNG, 10L, false);
    }

    @Nested
    class 트랜잭션_원자성 {

        @Test
        void saveAll이_실패하면_이전_이미지_행이_지워지지_않는다() {
            // given — 정상 1장 저장을 커밋해 둔다
            notionUploadRecorder.record("member-rollback", "page-rb", "제목", 10L, "https://s3/md",
                    List.of(relocated(0, "member-rollback/notion-image/page-rb/0.png")));
            String fileId = fileIdOf("member-rollback", "page-rb");
            assertThat(notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId)).hasSize(1);

            // when & then — 같은 순번 2건은 유니크 제약 위반 → 트랜잭션 전체 롤백
            assertThatThrownBy(() -> notionUploadRecorder.record("member-rollback", "page-rb", "제목", 10L,
                    "https://s3/md",
                    List.of(relocated(1, "k/1.png"), relocated(1, "k/dup.png"))))
                    .isInstanceOf(RuntimeException.class);

            List<NotionImage> survived = notionImageRepository.findAllByFileIdOrderByImageOrderAsc(fileId);
            assertThat(survived).extracting(NotionImage::getObjectKey)
                    .containsExactly("member-rollback/notion-image/page-rb/0.png");
        }
    }

    @Autowired
    kr.moondeuk.api.content.repository.ContentRepository contentRepository;

    String fileIdOf(String memberId, String notionPageId) {
        return contentRepository.findByMemberIdAndNotionPageId(memberId, notionPageId).orElseThrow().getId();
    }
}
