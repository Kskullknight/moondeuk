package kr.moondeuk.api.exam.service;

import kr.moondeuk.api.exam.domain.SourceQuiz;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class StubSourceQuizProvider implements SourceQuizPort {
    @Override
    public ExamSource fetchActiveQuizzes(String ownerId, List<String> folderIds) {
        // 임시: 폴더당 문항 2개 캔드. 실제 조회는 review 도메인 완성 후.
        // TODO(review 완성 시): review 활성퀴즈 조회 어댑터로 교체.
        List<SourceQuiz> sourceQuizzes = List.of(
                new SourceQuiz("stub-1", "스텁 질문 1",
                        List.of("보기 A", "보기 B", "보기 C", "보기 D"), "보기 A", "Notion · 스텁"),
                new SourceQuiz("stub-2", "스텁 질문 2",
                        List.of("보기 A", "보기 B", "보기 C", "보기 D"), "보기 B", "Notion · 스텁"));
        return new ExamSource(List.of("스텁 폴더"), sourceQuizzes);
    }
}
