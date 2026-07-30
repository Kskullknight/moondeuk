package kr.moondeuk.api.content.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

interface NotionImageJpaRepository extends JpaRepository<NotionImageJpaEntity, String> {

    List<NotionImageJpaEntity> findAllByFileIdOrderByImageOrderAsc(String fileId);

    // 벌크 DML로 즉시 실행한다 — 파생 deleteBy는 flush 시점까지 밀려
    // 같은 (file_id, image_order)의 재삽입이 삭제보다 먼저 실행돼 유니크 제약에 걸린다.
    @Modifying
    @Query("delete from NotionImageJpaEntity n where n.fileId = :fileId")
    void deleteAllByFileIdInBulk(@Param("fileId") String fileId);
}
