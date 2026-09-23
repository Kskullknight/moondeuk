package kr.moondeuk.api.review.reviewcard.application;

import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.reviewcard.application.dto.TodayReviewQuiz;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewReader;
import kr.moondeuk.api.review.reviewcard.repository.TodayReviewRow;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TodayReviewServiceTest {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Test
    void KST_모레0시_상한으로_연체_포함_조회하고_행을_그대로_매핑한다() {
        // given
        CapturingReader reader = new CapturingReader();
        reader.result = List.of(new TodayReviewRow("q1", "질문", "정답",
                Instant.parse("2026-07-23T09:00:00Z"), "공부 노트", SourceType.NOTION, true,
                List.of("정답", "오답1", "오답2", "오답3"), 1L));
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<TodayReviewQuiz> quizzes = service.today("member-1");

        // then — 행 → DTO 매핑
        assertThat(quizzes).singleElement().satisfies(q -> {
            assertThat(q.quizId()).isEqualTo("q1");
            assertThat(q.question()).isEqualTo("질문");
            assertThat(q.answer()).isEqualTo("정답");
            assertThat(q.dueAt()).isEqualTo(Instant.parse("2026-07-23T09:00:00Z"));
            assertThat(q.sourceName()).isEqualTo("공부 노트");
            assertThat(q.sourceType()).isEqualTo(SourceType.NOTION);
            assertThat(q.example()).isTrue();
            assertThat(q.choices()).containsExactly("정답", "오답1", "오답2", "오답3");
            assertThat(q.gradedCount()).isEqualTo(1L);
        });

        // then — 상한은 KST 자정에 정렬된 모레 0시, 하한 없음(연체 포함)
        assertThat(reader.memberId).isEqualTo("member-1");
        assertThat(reader.end.atZone(KST).toLocalTime()).isEqualTo(LocalTime.MIDNIGHT);
        assertThat(reader.end).isAfter(Instant.now());
        assertThat(Duration.between(Instant.now(), reader.end).toHours()).isLessThanOrEqualTo(48);
    }

    private static TodayReviewRow row(String id) {
        return new TodayReviewRow(id, "질문" + id, "정답" + id, Instant.parse("2026-12-01T09:00:00Z"),
                null, null, false, List.of("정답" + id, "b", "c", "d"), 0L);
    }

    @Test
    void practice_는_활성_카드_전부를_섞어서_limit_개만_돌려준다() {
        // given — 활성 카드 10건
        CapturingReader reader = new CapturingReader();
        reader.activeIds = IntStream.range(0, 10).mapToObj(i -> "q" + i).toList();
        reader.activeRows = reader.activeIds.stream().map(TodayReviewServiceTest::row).toList();
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<TodayReviewQuiz> quizzes = service.practice("member-1", 4);

        // then — 4건, 전부 원본 집합의 원소, 중복 없음, 리더에 memberId 와 4건짜리 요청 id 전달
        assertThat(reader.activeMemberId).isEqualTo("member-1");
        assertThat(reader.requestedIds).hasSize(4);
        assertThat(quizzes).hasSize(4);
        assertThat(quizzes).extracting(TodayReviewQuiz::quizId).doesNotHaveDuplicates()
                .allMatch(id -> id.startsWith("q"));
        assertThat(quizzes.get(0).choices()).hasSize(4);

        // then — 리더는 순서를 바꿔서 돌려주지만(구현부 CapturingReader), 서비스가 섞인 요청 순서로 되돌려준다
        assertThat(quizzes).extracting(TodayReviewQuiz::quizId).containsExactlyElementsOf(reader.requestedIds);
    }

    @Test
    void practice_limit_은_1_이상_500_이하로_절삭한다() {
        CapturingReader reader = new CapturingReader();
        reader.activeIds = IntStream.range(0, 600).mapToObj(i -> "q" + i).toList();
        reader.activeRows = reader.activeIds.stream().map(TodayReviewServiceTest::row).toList();
        TodayReviewService service = new TodayReviewService(reader);

        assertThat(service.practice("member-1", 9999)).hasSize(500);
        assertThat(service.practice("member-1", 0)).hasSize(1);
        assertThat(service.practice("member-1", -5)).hasSize(1);
    }

    @Test
    void practice_는_카드가_limit_보다_적으면_전부_준다() {
        CapturingReader reader = new CapturingReader();
        reader.activeIds = List.of("q0", "q1");
        reader.activeRows = List.of(row("q0"), row("q1"));
        TodayReviewService service = new TodayReviewService(reader);

        assertThat(service.practice("member-1", 300)).hasSize(2);
    }

    @Test
    void practice_는_리더가_준_순서를_섞는다() {
        // given — id 100건. 1/100! 확률로만 우연히 원래 순서와 같아지므로 사실상 셔플을 검증한다.
        List<String> expectedIds = IntStream.range(0, 100).mapToObj(i -> "q" + i).toList();
        CapturingReader reader = new CapturingReader();
        reader.activeIds = expectedIds;
        reader.activeRows = expectedIds.stream().map(TodayReviewServiceTest::row).toList();
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<String> actualIds = service.practice("member-1", 100).stream()
                .map(TodayReviewQuiz::quizId).toList();

        // then — 집합은 같지만 순서는 다르다
        assertThat(actualIds).containsExactlyInAnyOrderElementsOf(expectedIds)
                .isNotEqualTo(expectedIds);
    }

    @Test
    void practice_는_카드가_없으면_빈_목록() {
        CapturingReader reader = new CapturingReader();
        reader.activeIds = List.of();
        TodayReviewService service = new TodayReviewService(reader);

        assertThat(service.practice("member-1", 300)).isEmpty();
        assertThat(reader.requestedIds).isNullOrEmpty();
    }

    @Test
    void practice_는_2단계_보강에서_빠진_id_를_건너뛴다() {
        // given — 1단계 id 는 3건(q0·q1·q2)이지만, 2단계(보기 조인 있음)에는 q1 이 없다
        // (보기가 깨진 퀴즈 — 1단계엔 보기 조인이 없어 걸러지지 않고, 2단계엔 있어 빠진다)
        CapturingReader reader = new CapturingReader();
        reader.activeIds = List.of("q0", "q1", "q2");
        reader.activeRows = List.of(row("q0"), row("q2"));
        TodayReviewService service = new TodayReviewService(reader);

        // when
        List<TodayReviewQuiz> quizzes = service.practice("member-1", 10);

        // then — q1 은 조용히 빠지고 예외 없이 2건만 돌아온다
        assertThat(quizzes).hasSize(2);
        assertThat(quizzes).extracting(TodayReviewQuiz::quizId)
                .allMatch(id -> id.equals("q0") || id.equals("q2"));
    }

    static class CapturingReader implements TodayReviewReader {
        String memberId;
        Instant end;
        List<TodayReviewRow> result = List.of();
        List<String> activeIds = List.of();
        List<TodayReviewRow> activeRows = List.of();
        String activeMemberId;
        List<String> requestedIds;

        @Override
        public List<TodayReviewRow> findDueBefore(String memberId, Instant endExclusive) {
            this.memberId = memberId;
            this.end = endExclusive;
            return result;
        }

        @Override
        public List<TodayReviewRow> findDueInFolders(String memberId, List<String> folderIds, Instant nowInclusive) {
            return List.of();
        }

        @Override
        public List<String> findActiveQuizIds(String memberId) {
            this.activeMemberId = memberId;
            return activeIds;
        }

        @Override
        public List<TodayReviewRow> findActiveByQuizIds(String memberId, Collection<String> quizIds) {
            this.requestedIds = new ArrayList<>(quizIds);
            // 요청 순서와 다르게 돌려줘서 서비스가 picked 순서로 재정렬하는지 실제로 검증한다.
            List<TodayReviewRow> filtered = activeRows.stream()
                    .filter(row -> quizIds.contains(row.quizId()))
                    .collect(Collectors.toCollection(ArrayList::new));
            Collections.reverse(filtered);
            return filtered;
        }
    }
}
