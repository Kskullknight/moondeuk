package kr.moondeuk.api.review.quiz.repository;

import java.util.List;

// 폴더별 진척도 읽기 모델 — 진척도 = 마지막 채점이 EASY(가장 높은 기억 등급)인 퀴즈의 비율
public interface FolderProgressReader {

    List<FolderMasteredRow> masteredCountsByMember(String memberId);

    // 폴더 하나의 진척도 분자 — 단건 조회(DEV-401)가 전 폴더 집계를 피하기 위해 분리
    long masteredCount(String folderId);
}
