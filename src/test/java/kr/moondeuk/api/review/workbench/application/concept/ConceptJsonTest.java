package kr.moondeuk.api.review.workbench.application.concept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.exception.QuizJsonParseException;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.ConceptNode;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.ConceptQuiz;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.MergeGroup;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.Segmentation;
import kr.moondeuk.api.review.workbench.application.concept.ConceptJson.Verdict;
import kr.moondeuk.api.review.workbench.domain.QuizRule;
import kr.moondeuk.api.review.workbench.domain.Violation.Source;

// 개념 실험 구조화 응답 파서 — 관대하게 읽고(항목 하나의 위반은 그 항목만), JSON 자체가 깨졌을 때만 예외
class ConceptJsonTest {

    private final ConceptJson json = new ConceptJson();

    @Test
    void 병합_응답은_묶음마다_이름_정의_번호를_읽고_정수가_아닌_번호는_버린다() {
        List<MergeGroup> groups = json.parseMerge("""
                {"groups":[{"name":"PCB","definition":"d","members":[1,3,"x",2.5]},{"name":"스레드","definition":"","members":[]}]}
                """);

        assertThat(groups).hasSize(2);
        assertThat(groups.get(0).members()).containsExactly(1, 3);
        assertThat(groups.get(1).members()).isEmpty();
    }

    @Test
    void 분할_응답은_이름이_빈_개념을_버리고_조각_번호를_읽는다() {
        Segmentation segmentation = json.parseSegmentation("""
                {"learningGoal":"목표","concepts":[{"name":"프로세스","definition":"d","fragments":[1,2]},{"name":"","definition":"x","fragments":[3]}]}
                """);

        assertThat(segmentation.learningGoal()).isEqualTo("목표");
        assertThat(segmentation.concepts()).hasSize(1);
        assertThat(segmentation.concepts().get(0).fragments()).containsExactly(1, 2);
    }

    @Test
    void 문항_응답은_conceptIndex_가_없거나_정수가_아니면_null_로_두고_구조_위반_항목은_버린다() {
        List<ConceptQuiz> quizzes = json.parseQuizzes("""
                {"quizzes":[
                  {"conceptIndex":2,"question":"q1","answer":"a","choices":["a","b","c","d"],"negative":true},
                  {"question":"q2","answer":"a","choices":["a","b","c","d"]},
                  {"conceptIndex":"3","question":"q3","answer":"a","choices":["a","b"]},
                  "not-an-object"
                ]}
                """);

        assertThat(quizzes).hasSize(3);
        assertThat(quizzes.get(0).conceptIndex()).isEqualTo(2);
        assertThat(quizzes.get(0).negative()).isTrue();
        assertThat(quizzes.get(1).negative()).isFalse();
        assertThat(quizzes.get(1).conceptIndex()).isNull();
        assertThat(quizzes.get(2).conceptIndex()).isNull();
        assertThat(quizzes.get(2).quiz().choices()).containsExactly("a", "b");
    }

    @Test
    void 깨진_JSON_과_객체가_아닌_최상위는_파싱_예외() {
        assertThatThrownBy(() -> json.parseMerge("{\"groups\":[")).isInstanceOf(QuizJsonParseException.class);
        assertThatThrownBy(() -> json.parseQuizzes("[]")).isInstanceOf(QuizJsonParseException.class);
    }

    @Test
    void 개념명_정의_분리는_첫_콜론_기준이고_콜론이_없으면_전체가_개념명() {
        assertThat(ConceptJson.splitNameDefinition(" PCB : 프로세스 제어 블록: 자료구조 "))
                .containsExactly("PCB", "프로세스 제어 블록: 자료구조");
        assertThat(ConceptJson.splitNameDefinition("스레드")).containsExactly("스레드", "");
        assertThat(ConceptJson.splitNameDefinition("fork()： 복사")).containsExactly("fork()", "복사");
    }

    @Test
    void 판정_응답은_문항_번호와_위반을_읽고_모르는_규칙_정수_아닌_번호는_버린다() {
        List<Verdict> verdicts = json.parseVerdicts("""
                {"verdicts":[
                  {"quiz":1,"violations":[{"rule":"A5","reason":"보기 3도 정답 가능"},{"rule":"ZZ","reason":"x"}]},
                  {"quiz":2,"violations":[]},
                  {"quiz":"3","violations":[{"rule":"Q1","reason":"길다"}]},
                  {"quiz":4,"violations":[{"rule":"OVERFLOW","reason":"코드 전용 규칙은 무시"}]}
                ]}
                """);

        assertThat(verdicts).hasSize(3);
        assertThat(verdicts.get(0).quiz()).isEqualTo(1);
        assertThat(verdicts.get(0).violations()).hasSize(1);
        assertThat(verdicts.get(0).violations().get(0).rule()).isEqualTo(QuizRule.A5);
        assertThat(verdicts.get(0).violations().get(0).source()).isEqualTo(Source.JUDGE);
        assertThat(verdicts.get(0).violations().get(0).reason()).isEqualTo("보기 3도 정답 가능");
        assertThat(verdicts.get(1).violations()).isEmpty();
        assertThat(verdicts.get(2).quiz()).isEqualTo(4);
        assertThat(verdicts.get(2).violations()).isEmpty();
    }

    @Test
    void 판정_응답에_verdicts_가_없으면_빈_목록() {
        assertThat(json.parseVerdicts("{}")).isEmpty();
    }
    @Test
    void 지식_노드_응답은_제목_없는_노드를_버리고_문자열이_아닌_배열_항목은_그_항목만_버린다() {
        List<ConceptNode> nodes = json.parseNodes("""
                {"nodes":[
                  {"title":"가상 메모리 페이징","summary":"요약","key_mechanisms":["페이지 테이블로 변환", 7, " "],"trade_offs":["TLB 미스 비용"]},
                  {"title":" ","summary":"x","key_mechanisms":[],"trade_offs":[]},
                  "문자열 항목"
                ]}
                """);

        assertThat(nodes).containsExactly(
                new ConceptNode("가상 메모리 페이징", "요약", List.of("페이지 테이블로 변환"), List.of("TLB 미스 비용")));
        assertThat(nodes.get(0).definition()).isEqualTo("요약 | 메커니즘: 페이지 테이블로 변환 | 조건·트레이드오프: TLB 미스 비용");
    }

    @Test
    void 지식_노드_정의는_비어_있는_부분을_생략한다() {
        assertThat(new ConceptNode("t", "요약만", List.of(), List.of()).definition()).isEqualTo("요약만");
        assertThat(new ConceptNode("t", "", List.of("a", "b"), List.of()).definition()).isEqualTo("메커니즘: a; b");
    }
}
