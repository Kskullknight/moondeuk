package kr.moondeuk.api.content.domain;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

// 노션 페이지 본문에 있던 그림을 우리 저장소로 옮겨 보관한 기록. notion_image 테이블에 매핑된다.
// 원본 그대로가 아니라 전달 규격(ImageDeliveryLimits)에 맞춘 파생본일 수 있다.
// imageOrder는 본문 등장 순서이며, 그 순서가 곧 모델에 전달되는 순서다.
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotionImage {

    private String id;
    private String fileId;
    private int imageOrder;
    // 재업로드 시 "이전 키 집합 - 새 키 집합" 차집합으로 고아 객체를 정리하기 위해 저장한다
    private String objectKey;
    private String url;
    private ImageType imageType;
    private long imageSize;
    private Instant createdAt;

    public static NotionImage create(String id, String fileId, int imageOrder, String objectKey,
                                     String url, ImageType imageType, long imageSize) {
        NotionImage image = new NotionImage();
        image.id = id;
        image.fileId = fileId;
        image.imageOrder = imageOrder;
        image.objectKey = objectKey;
        image.url = url;
        image.imageType = imageType;
        image.imageSize = imageSize;
        image.createdAt = Instant.now();
        return image;
    }

    public static NotionImage reconstitute(String id, String fileId, int imageOrder, String objectKey,
                                           String url, ImageType imageType, long imageSize, Instant createdAt) {
        NotionImage image = new NotionImage();
        image.id = id;
        image.fileId = fileId;
        image.imageOrder = imageOrder;
        image.objectKey = objectKey;
        image.url = url;
        image.imageType = imageType;
        image.imageSize = imageSize;
        image.createdAt = createdAt;
        return image;
    }
}
