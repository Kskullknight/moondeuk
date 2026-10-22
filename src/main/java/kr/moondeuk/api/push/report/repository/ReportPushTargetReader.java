package kr.moondeuk.api.push.report.repository;

import java.util.Optional;

/** 회독 완료 푸시 대상(DEV-632) — 폴더 주인과 알림 제목에 쓸 폴더명. 지워진 폴더면 비어 있다. */
public interface ReportPushTargetReader {

    Optional<ReportPushTarget> findByFolderId(String folderId);

    record ReportPushTarget(String memberId, String folderName) {
    }
}
