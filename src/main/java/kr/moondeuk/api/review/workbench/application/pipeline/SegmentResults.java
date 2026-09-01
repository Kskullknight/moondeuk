package kr.moondeuk.api.review.workbench.application.pipeline;

import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration;
import kr.moondeuk.api.review.generation.application.dto.SegmentGeneration.SegmentQuizzes;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;

import java.util.List;

// 세그먼트 꼬리(SegmentQuizGenerator) 결과를 워크벤치 결과 형태로 옮기는 공용 매핑 — structural·semantic 공유
final class SegmentResults {

    private SegmentResults() {
    }

    static List<GeneratedQuiz> quizzes(SegmentGeneration generation) {
        return generation.segments().stream()
                .flatMap(segment -> segment.quizzes().stream()
                        .map(q -> new GeneratedQuiz(q.question(), q.answer(), q.choices(),
                                new Provenance(segment.chunkStart(), segment.chunkEnd()))))
                .toList();
    }

    static List<Group> groups(SegmentGeneration generation) {
        return generation.segments().stream().map(SegmentResults::group).toList();
    }

    private static Group group(SegmentQuizzes segment) {
        return new Group(segment.segment(), segment.chunkStart(), segment.chunkEnd(), segment.weight(),
                segment.reason(), segment.allocated(), segment.quizCount());
    }
}
