package kr.moondeuk.api.review.generation.domain;

import java.util.List;
import java.util.stream.Stream;

import kr.moondeuk.api.review.quiz.domain.QuizCommand;

// 생성 거절 안내를 문항으로 포장한 "가짜 문항" 감지 규칙 (DEV-568).
// 판독 불가 자료를 받은 모델이 스키마 강제 아래에서 "문제를 만들 수 없습니다"류 안내를 유효한 4지선다 구조로
// 지어내는 사례가 관측됐다(2026-09-29, 회전 사진). 프롬프트가 1차로 빈 배열 반환을 지시하고, 여기서 누수를 걸러낸다.
// 오탐 방지를 위해 "만들 수 없" 단독이 아니라 출제 행위를 가리키는 메타 표현만 잡는다 — 감지된 문항은 드롭되므로
// 오탐 비용이 전제 표현 계측(McqPremisePolicy)보다 높다.
public final class RefusalQuizPolicy {

    private RefusalQuizPolicy() {
    }

    // 공백 제거 후 매칭하므로 표현도 공백 없이 쓴다 — "만들 수 없"/"만들수없" 같은 띄어쓰기 변형을 흡수한다.
    private static final List<String> REFUSAL_PHRASES = List.of(
            "문제를만들수없", "문제를생성할수없", "퀴즈를만들수없", "퀴즈를생성할수없", "출제할수없",
            "핵심개념이없", "학습할내용이없", "학습할만한내용이없",
            "유효한자료", "정상스캔", "텍스트인식불가",
            "자료를제공해주", "다른자료를제공", "다시업로드"
    );

    // 질문·정답·보기 어디에 있어도 거절 안내로 본다 — 관측 사례는 보기("유효한 자료 없음")에도 흔적이 남았다.
    public static boolean isRefusal(QuizCommand quiz) {
        if (quiz == null) {
            return false;
        }
        String normalized = Stream.concat(
                        Stream.of(quiz.question(), quiz.answer()),
                        quiz.choices() == null ? Stream.empty() : quiz.choices().stream())
                .filter(text -> text != null)
                .reduce("", String::concat)
                .replaceAll("\\s+", "");
        return REFUSAL_PHRASES.stream().anyMatch(normalized::contains);
    }
}
