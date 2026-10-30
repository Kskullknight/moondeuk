package kr.moondeuk.api.review.workbench.api.dto;

import java.time.Instant;
import java.util.List;

// 재생성 워크벤치용 폴더 상태 + 활성 퀴즈·개념 — 개념별 오답 개수 표와 재생성 이력 복원에 쓴다(DEV-634)
public record RegenFolderResponse(Folder folder, List<QuizItem> quizzes) {

	// regeneratedAt/activeRegenerationJobId 는 quiz_folder 의 재생성 상태, inProgressCycle 은 완료되지 않은 회독(없으면 null)
	public record Folder(String folderId, String name, Instant regeneratedAt, String activeRegenerationJobId,
						 InProgressCycle inProgressCycle) {
	}

	public record InProgressCycle(int cycleNo, Instant periodStart) {
	}

	// topicTitle/conceptName 은 문항에 개념이 없으면 null
	public record QuizItem(String quizId, String question, List<String> choices, String answer,
						   String topicId, String topicTitle, String conceptId, String conceptName) {
	}
}
