package kr.moondeuk.api.review.quiz.repository;

import java.util.List;

// 폴더별 진척도 읽기 모델(DEV-412) — 진척도 분자 = Σ min(max_stability / 7, 1)
// ("일주일 뒤 90% 기억 상태에 도달한 적 있는" 퀴즈의 부분 점수 합, 정의는 FolderProgress 참조).
public interface FolderProgressReader {

    List<FolderProgressRow> progressSumsByMember(String memberId);

    // 폴더 하나의 진척도 분자 — 단건 조회(DEV-401)가 전 폴더 집계를 피하기 위해 분리
    double progressSum(String folderId);
}
