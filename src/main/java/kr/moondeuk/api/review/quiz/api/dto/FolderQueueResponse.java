package kr.moondeuk.api.review.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import kr.moondeuk.api.review.quiz.application.dto.FolderQueueQuiz;
import kr.moondeuk.api.review.quiz.domain.SourceType;

import java.util.List;

@Schema(description = "폴더 큐 — 폴더 한 곳의 활성 퀴즈 전부(퀴즈 id 오름차순). 잠금화면 기본 큐용")
public record FolderQueueResponse(List<Quiz> quizzes) {

    // FSRS 를 쓰지 않는 큐라 dueAt·gradedCount 가 없다. 문제는 항상 객관식으로 낸다.
    public record Quiz(
            @Schema(description = "퀴즈 ID") String quizId,
            @Schema(description = "문제") String question,
            @Schema(description = "정답(보기 중 하나의 텍스트)") String answer,
            @Schema(description = "생성 원본 파일 ID — 회독 순환 큐의 파일 그룹핑 키(DEV-649). 출처 미기록 퀴즈면 null") String sourceFileId,
            @Schema(description = "생성 원본 소스 이름. 출처 미기록 퀴즈면 null") String sourceName,
            @Schema(description = "생성 원본 소스 타입. 출처 미기록 퀴즈면 null") SourceType sourceType,
            @Schema(description = "예시 폴더의 퀴즈 여부") boolean example,
            @Schema(description = "객관식 보기(저장 순서)") List<String> choices,
            @Schema(description = "이번 회독에 1회 이상 풀었는가 — 폴더 목록 cycleSolvedCount 와 같은 창(직전 회독 완료·재생성 이후). "
                    + "클라가 로컬 회독 진행(로그아웃·재설치·기기 교차로 유실)을 서버 기준으로 복원하는 데 쓴다") boolean solvedInCycle) {
    }

    public static FolderQueueResponse from(List<FolderQueueQuiz> quizzes) {
        return new FolderQueueResponse(quizzes.stream()
                .map(q -> new Quiz(q.quizId(), q.question(), q.answer(), q.sourceFileId(), q.sourceName(),
                        q.sourceType(), q.example(), q.choices(), q.solvedInCycle()))
                .toList());
    }
}
