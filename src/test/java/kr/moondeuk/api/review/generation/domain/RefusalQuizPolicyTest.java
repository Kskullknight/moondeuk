package kr.moondeuk.api.review.generation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;

class RefusalQuizPolicyTest {

    @Nested
    class 거절_문항_감지 {

        @Test
        void 실제_관측된_거절_문항을_감지한다() {
            // DEV-568 관측 사례(2026-09-29, 회전 사진) — 거절 안내가 4지선다 문항으로 포장돼 나왔다.
            QuizCommand observed = new QuizCommand(
                    "학습 자료에서 추출할 수 있는 핵심 개념이 없어 문제를 만들 수 없습니다. 유효한 자료를 제공해 주세요.",
                    "유효한 자료 없음",
                    List.of("방향 오류", "정상 스캔 필요", "유효한 자료 없음", "텍스트 인식 불가"));

            assertThat(RefusalQuizPolicy.isRefusal(observed)).isTrue();
        }

        @Test
        void 생성_불가_안내_변형도_감지한다() {
            QuizCommand refusal = new QuizCommand(
                    "자료를 인식할 수 없어 퀴즈를 생성할 수 없습니다.",
                    "다른 자료 필요",
                    List.of("다른 자료 필요", "A", "B", "C"));

            assertThat(RefusalQuizPolicy.isRefusal(refusal)).isTrue();
        }

        @Test
        void 띄어쓰기가_달라도_감지한다() {
            QuizCommand refusal = new QuizCommand(
                    "핵심 개념이 없어 문제를 만들수없습니다.",
                    "자료 없음",
                    List.of("자료 없음", "A", "B", "C"));

            assertThat(RefusalQuizPolicy.isRefusal(refusal)).isTrue();
        }

        @Test
        void 정상_문항은_감지하지_않는다() {
            QuizCommand normal = new QuizCommand(
                    "연결 지향 방식으로 신뢰성 있는 전송을 보장하는 프로토콜은?",
                    "TCP",
                    List.of("UDP", "ICMP", "TCP", "ARP"));

            assertThat(RefusalQuizPolicy.isRefusal(normal)).isFalse();
        }

        @Test
        void 만들다_동사가_들어간_정상_문항은_감지하지_않는다() {
            // "만들 수 없" 단독이 아니라 "문제를/퀴즈를 만들 수 없" 같은 메타 표현만 잡는다 — 오탐 방지.
            QuizCommand normal = new QuizCommand(
                    "화학 반응만으로는 만들 수 없는 원소 변환 과정은?",
                    "핵융합",
                    List.of("핵융합", "산화", "환원", "중화"));

            assertThat(RefusalQuizPolicy.isRefusal(normal)).isFalse();
        }
    }
}
