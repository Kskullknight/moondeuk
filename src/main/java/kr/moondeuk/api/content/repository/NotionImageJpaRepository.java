package kr.moondeuk.api.content.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface NotionImageJpaRepository extends JpaRepository<NotionImageJpaEntity, String> {

    List<NotionImageJpaEntity> findAllByFileIdOrderByImageOrderAsc(String fileId);

    // 회원 탈퇴 purge에서 파일에 딸린 이미지 S3 객체를 지우기 위한 조회
    List<NotionImageJpaEntity> findAllByFileIdIn(Collection<String> fileIds);

    // 벌크 DML로 즉시 실행한다 — 파생 deleteBy는 flush 시점까지 밀려
    // 같은 (file_id, image_order)의 재삽입이 삭제보다 먼저 실행돼 유니크 제약에 걸린다.
    @Modifying
    @Query("delete from NotionImageJpaEntity n where n.fileId = :fileId")
    void deleteAllByFileIdInBulk(@Param("fileId") String fileId);
}
