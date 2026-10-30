package kr.moondeuk.api.review.topic.domain;

import java.util.List;

public interface TopicRepository {

    List<Topic> saveAll(List<Topic> topics);

    /** 폴더의 주제를 (file_id, seq) 순으로. */
    List<Topic> findAllByFolderId(String folderId);

    /** 회원 탈퇴 purge 용 — 폴더들의 주제 ID(개념 삭제에 먼저 필요). */
    List<String> findIdsByFolderIdIn(List<String> folderIds);

    void deleteAllByFolderIdIn(List<String> folderIds);
}
