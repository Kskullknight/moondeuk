package kr.moondeuk.api.review.quiz.application;

import kr.moondeuk.api.exam.service.ExamService;
import kr.moondeuk.api.member.application.MemberRegisteredEvent;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * 가입 시 예시 퀴즈 폴더 시드(DEV-394) — 퀴즈 0건 신규 사용자의 빈 홈 방지.
 *
 * {@link MemberRegisteredEvent}는 신규 가입에서만 발행되므로 재로그인·다기기 로그인·탈퇴 유예
 * 복구에서는 재시드되지 않는다. 동기 리스너라 로그인 트랜잭션 안에서 회원 생성과 원자적으로 묶인다.
 *
 * 복습 카드는 현재 시각 due 로 만들어 바로 오늘의 복습에 실리지만, 예시 폴더({@code example=true})는
 * 클라이언트가 잠금화면 큐에서만 제외한다(DEV-379 정책 — 홈·복습·모의고사는 일반 폴더와 동일).
 * 삭제·비활성화도 일반 폴더와 동일하게 동작한다(자동 정리 없음).
 *
 * 예시 폴더로 **예시 모의고사도 함께 시드**한다(DEV-397) — 신규 유저의 빈 모의고사 탭 방지.
 * 이름·문항은 일반 생성 경로({@link ExamService#createExam})와 동일 규칙("문득 사용법 모의고사",
 * 5문항 셔플 스냅샷)이라 이후 폴더를 지우거나 꺼도 시험은 일반 시험처럼 남는다.
 */
@Component
public class ExampleQuizFolderSeeder {

    static final String FOLDER_NAME = "문득 사용법";

    // DEV-379 확정 콘텐츠(2026-08-05) — 서비스 소개 겸용 5문항. 문구 변경은 기획 확정을 거친다.
    // 3번 문항은 2등급 UI 전환(DEV-412)에 맞춰 "기억났어요" 기준으로 정정(DEV-420).
    // 정답을 첫 원소로 적지만 저장 순서는 draftToQuiz 가 셔플하므로 계정마다 정답 위치가 분산된다(DEV-420).
    static final List<QuizCommand> EXAMPLE_QUIZZES = List.of(
            new QuizCommand("문득이 퀴즈를 만드는 원본 소스는?", "노션 페이지와 파일(md/pdf)",
                    List.of("노션 페이지와 파일(md/pdf)", "직접 타이핑한 메모", "웹 북마크", "사진 촬영")),
            new QuizCommand("문득이 복습 시점을 정하는 방식은?", "잊어버릴 때쯤 다시 보여주는 간격 반복",
                    List.of("잊어버릴 때쯤 다시 보여주는 간격 반복", "매일 같은 시간에 전부 출제",
                            "무작위 출제", "최신 퀴즈부터 순서대로")),
            new QuizCommand("복습에서 \"기억났어요\"를 고르면?", "다음 복습이 더 멀어져요",
                    List.of("다음 복습이 더 멀어져요", "다음 복습이 더 가까워져요",
                            "퀴즈가 삭제돼요", "복습 주기가 초기화돼요")),
            new QuizCommand("모의고사는 어떤 기능일까요?", "폴더의 퀴즈를 한번에 모아 푸는 객관식 시험",
                    List.of("폴더의 퀴즈를 한번에 모아 푸는 객관식 시험", "오늘 복습할 퀴즈만 보여주는 기능",
                            "퀴즈를 직접 만드는 기능", "노션 페이지를 검색하는 기능")),
            new QuizCommand("비활성화한 폴더의 퀴즈는 어떻게 될까요?", "복습 대기열에서 빠져요",
                    List.of("복습 대기열에서 빠져요", "즉시 삭제돼요",
                            "하루 한 번만 나와요", "모의고사에서만 나와요")));

    private final QuizFolderRepository folderRepository;
    private final ReviewCardService reviewCardService;
    private final ExamService examService;

    public ExampleQuizFolderSeeder(QuizFolderRepository folderRepository,
                                   ReviewCardService reviewCardService,
                                   ExamService examService) {
        this.folderRepository = folderRepository;
        this.reviewCardService = reviewCardService;
        this.examService = examService;
    }

    @EventListener
    public void onMemberRegistered(MemberRegisteredEvent event) {
        QuizFolder folder = QuizFolder.createExample(event.memberId(), FOLDER_NAME, EXAMPLE_QUIZZES);
        folderRepository.save(folder);
        reviewCardService.initializeCards(
                folder.getQuizzes().stream().map(Quiz::getId).toList(), Instant.now());
        examService.createExam(event.memberId(), List.of(folder.getId()));
    }
}
