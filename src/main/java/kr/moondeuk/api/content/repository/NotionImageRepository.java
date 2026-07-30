package kr.moondeuk.api.content.repository;

import kr.moondeuk.api.content.domain.NotionImage;

import java.util.List;

public interface NotionImageRepository {

    // 정렬을 암묵적으로 기대하지 않고 쿼리에 명시한다 — 이 순서가 곧 모델 전달 순서다
    List<NotionImage> findAllByFileIdOrderByImageOrderAsc(String fileId);

    void saveAll(List<NotionImage> images);

    void deleteByFileId(String fileId);
}
