package kr.moondeuk.api.review.generation.domain.staged;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.domain.staged.EvidenceLocator.Location;

class EvidenceLocatorTest {

    private static final List<Fragment> SENTENCES = List.of(
            new Fragment(0, 0, "p3", "프로세스는 실행 중인 프로그램이다."),
            new Fragment(1, 0, "p3", "각 프로세스는 PCB 로 관리된다."),
            new Fragment(2, 0, "p4", "스레드는 프로세스 안의 실행 흐름으로, 코드·데이터·파일을 공유한다."),
            new Fragment(3, 0, "p5", "문맥 교환 때 커널은 레지스터 값을 PCB 에 저장한다."));

    // 불릿 한 줄짜리 노트는 정규화하면 6자 미만이라 조각이 전부 버려졌다 — 그대로 들어 있으면 일치로 친다(세계사 PDF 실측)
    @Test
    void 짧은_불릿_근거도_원문에_그대로_있으면_일치() {
        List<Fragment> sentences = List.of(
                new Fragment(0, 0, "p6", "## 옹정제"),
                new Fragment(1, 0, "p6", "- 군기처(총아)"),
                new Fragment(2, 0, "p7", "- 지정은제 확립"));

        Location location = EvidenceLocator.locate("- 군기처(총아)", sentences);

        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).containsExactly(6);
    }

    @Test
    void 짧은_근거가_원문에_없으면_여전히_불일치() {
        Location location = EvidenceLocator.locate("- 평화 5원칙", SENTENCES);

        assertThat(location.matched()).isFalse();
    }

    @Test
    void 근거가_문장에_그대로_있으면_그_문장의_쪽수() {
        // when
        Location location = EvidenceLocator.locate("각 프로세스는 PCB 로 관리된다.", SENTENCES);

        // then
        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).containsExactly(3);
    }

    @Test
    void 띄어쓰기_문장부호_마크다운_기호가_달라도_찾는다() {
        // when
        Location location = EvidenceLocator.locate("- 스레드는 **프로세스 안의 실행 흐름**으로 코드, 데이터, 파일을 공유한다",
                SENTENCES);

        // then
        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).containsExactly(4);
    }

    @Test
    void 페이지_경계에_걸친_근거는_두_쪽() {
        // when — 4쪽 끝 문장과 5쪽 첫 문장을 이어 옮겼다
        Location location = EvidenceLocator.locate("파일을 공유한다. 문맥 교환 때 커널은 레지스터 값을", SENTENCES);

        // then
        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).containsExactly(4, 5);
    }

    @Test
    void 줄바꿈으로_나눈_두_문장은_각각_찾는다() {
        // when
        Location location = EvidenceLocator.locate("프로세스는 실행 중인 프로그램이다.\n문맥 교환 때 커널은 레지스터 값을 PCB 에 저장한다.",
                SENTENCES);

        // then
        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).containsExactly(3, 5);
    }

    @Test
    void 일부만_바꿔_옮겨도_대부분_겹치면_일치() {
        // when — 끝 어미만 다르다
        Location location = EvidenceLocator.locate("문맥 교환 때 커널은 레지스터 값을 PCB 에 저장함", SENTENCES);

        // then
        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).containsExactly(5);
    }

    @Test
    void 원문에_없는_근거는_불일치이고_청크_전체_쪽수() {
        // when
        Location location = EvidenceLocator.locate("세마포어는 정수 변수로 임계 구역 진입을 제어한다.", SENTENCES);

        // then
        assertThat(location.matched()).isFalse();
        assertThat(location.pages()).containsExactly(3, 4, 5);
    }

    @Test
    void 근거가_비었거나_쪽수_라벨이_없으면_빈_쪽수() {
        // given — md·txt 처럼 쪽수 라벨이 없는 문장
        List<Fragment> unlabeled = List.of(new Fragment(0, 0, null, "프로세스는 실행 중인 프로그램이다."));

        // when & then
        assertThat(EvidenceLocator.locate("", SENTENCES).matched()).isFalse();
        Location location = EvidenceLocator.locate("프로세스는 실행 중인 프로그램이다.", unlabeled);
        assertThat(location.matched()).isTrue();
        assertThat(location.pages()).isEmpty();
    }
}
