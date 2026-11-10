package kr.moondeuk.api.review.generation.queue.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.FilterVerdict;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.VocabEntry;

// 큐 경로 행의 JSON 컬럼(DEV-694) — 청크 문장·묶음 개념·생성 문항·필터 판정·단어 항목이 재전달·재시작 뒤에도 같은 값으로 돌아와야
// 다음 단계 결과가 같다.
class QueueJsonTest {

    @Test
    void 청크_문장_묶음_개념_생성_문항_판정_단어_항목을_손실_없이_왕복한다() {
        // given
        List<Fragment> sentences = List.of(new Fragment(12, 2, "p11", "세포는 기본 단위다."), new Fragment(13, 2, null, "끝."));
        List<QueueJson.BatchConcept> concepts = List.of(new QueueJson.BatchConcept("k-1", 11, "세포", "생명의 단위"));
        List<GeneratedQuiz> quizzes = List.of(new GeneratedQuiz("세포란?", "단위", List.of("단위", "원자"), 1, true,
                "세포는 기본 단위다.", List.of(11), true), new GeneratedQuiz("Q", "A", List.of("A", "B"), null, false, null,
                List.of(), false));
        List<FilterVerdict> verdicts = List.of(new FilterVerdict(1, true, "ok", 90, false, false),
                new FilterVerdict(2, false, "bad", null, true, true));
        List<VocabEntry> vocab = List.of(new VocabEntry("apple", "사과", "apple - 사과", List.of(3), true));

        // when & then
        assertThat(QueueJson.sentences(QueueJson.write(sentences))).isEqualTo(sentences);
        assertThat(QueueJson.concepts(QueueJson.write(concepts))).isEqualTo(concepts);
        assertThat(QueueJson.quizzes(QueueJson.write(quizzes))).isEqualTo(quizzes);
        assertThat(QueueJson.verdicts(QueueJson.write(verdicts))).isEqualTo(verdicts);
        assertThat(QueueJson.vocab(QueueJson.write(vocab))).isEqualTo(vocab);
    }

    @Test
    void 모르는_필드가_있는_행_JSON_도_읽는다() {
        // given — DEV-705: 다음 릴리스가 필드를 더해 저장한 행을 이번 릴리스 태스크가 이어서 처리하는 배포 구간
        String json = "[{\"conceptId\":\"k-1\",\"index\":11,\"name\":\"세포\",\"definition\":\"생명의 단위\",\"source\":\"p3\"}]";

        // when
        List<QueueJson.BatchConcept> concepts = QueueJson.concepts(json);

        // then
        assertThat(concepts).containsExactly(new QueueJson.BatchConcept("k-1", 11, "세포", "생명의 단위"));
    }

    @Test
    void 깨진_JSON_은_상태로_읽지_않는다() {
        assertThatThrownBy(() -> QueueJson.quizzes("[{")).isInstanceOf(IllegalStateException.class);
    }
}
