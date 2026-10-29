package kr.moondeuk.api.review.report.application;

import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.report.api.dto.FolderReportDetailResponse;
import kr.moondeuk.api.review.report.api.dto.FolderReportListResponse;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.domain.ReportAccess;
import kr.moondeuk.api.review.report.domain.ReportFreeTrialRepository;
import kr.moondeuk.api.review.report.exception.FolderReportAccessDeniedException;
import kr.moondeuk.api.review.report.exception.FolderReportNotFoundException;
import kr.moondeuk.api.review.report.exception.ReportFreeTrialUsedException;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader.SolvedQuizRow;
import kr.moondeuk.api.review.topic.domain.Concept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

// 리포트 조회(DEV-631). payload를 저장하지 않으므로 열 때마다 기간 내 review_log를 집계한다.
// 정답 = GOOD·EASY(현 클라이언트는 객관식 정답→GOOD·오답→AGAIN 바이너리만 보낸다),
// 퀴즈를 기간 내 여러 번 풀면 마지막 풀이가 정답 여부를 정한다.
@Service
public class FolderReportQueryService {

    // 습관 지표의 "풀이한 날"은 사용자 체감 날짜 기준 — 서버는 UTC로 저장하므로 KST로 묶는다.
    private static final ZoneId USER_ZONE = ZoneId.of("Asia/Seoul");

    private final FolderReportRepository folderReportRepository;
    private final QuizFolderRepository quizFolderRepository;
    private final TopicRepository topicRepository;
    private final ConceptRepository conceptRepository;
    private final FolderReportQueryReader reader;
    private final ReportAccessPolicy accessPolicy;
    private final ReportFreeTrialRepository freeTrialRepository;
    private final RegenerationAccessPolicy regenerationPolicy;

    public FolderReportQueryService(FolderReportRepository folderReportRepository,
                                    QuizFolderRepository quizFolderRepository,
                                    TopicRepository topicRepository,
                                    ConceptRepository conceptRepository,
                                    FolderReportQueryReader reader,
                                    ReportAccessPolicy accessPolicy,
                                    ReportFreeTrialRepository freeTrialRepository,
                                    RegenerationAccessPolicy regenerationPolicy) {
        this.folderReportRepository = folderReportRepository;
        this.quizFolderRepository = quizFolderRepository;
        this.topicRepository = topicRepository;
        this.conceptRepository = conceptRepository;
        this.reader = reader;
        this.accessPolicy = accessPolicy;
        this.freeTrialRepository = freeTrialRepository;
        this.regenerationPolicy = regenerationPolicy;
    }

    @Transactional(readOnly = true)
    public FolderReportListResponse list(String memberId, String folderId) {
        List<QuizFolder> folders = folderId != null
                ? quizFolderRepository.findById(folderId)
                        .filter(folder -> folder.isOwnedBy(memberId)).stream().toList()
                : quizFolderRepository.findAllByMemberId(memberId);

        List<FolderReportListResponse.Item> items = folders.stream()
                .flatMap(folder -> {
                    List<FolderReport> history = folderReportRepository.findAllByFolderId(folder.getId());
                    return history.stream()
                            .filter(report -> !report.isInProgress())
                            .map(report -> {
                                // 목록 행의 정답률 표기용 — 회독 수가 적어 리포트별 집계 비용은 미미하다.
                                // 델타는 클라이언트가 같은 폴더의 연속 회독으로 계산한다.
                                Aggregation counts = aggregate(folder.getId(),
                                        report.windowFrom(history), report.getCompletedAt());
                                return new FolderReportListResponse.Item(report.getId(), folder.getId(),
                                        folder.getName(), report.getCycleNo(), report.getPeriodStart(),
                                        report.getCompletedAt(), report.getReadAt(),
                                        counts.totalCount(), counts.correctCount());
                            });
                })
                .sorted(Comparator.comparing(FolderReportListResponse.Item::completedAt).reversed())
                .toList();
        return new FolderReportListResponse(items);
    }

    @Transactional
    public FolderReportDetailResponse detail(String memberId, String reportId) {
        FolderReport report = findOwnedCompleted(memberId, reportId);
        QuizFolder folder = quizFolderRepository.findById(report.getFolderId())
                .orElseThrow(() -> new FolderReportNotFoundException(reportId));

        List<FolderReport> history = folderReportRepository.findAllByFolderId(report.getFolderId());
        QuizFolderRepository.RegenerationState regenState = quizFolderRepository.regenerationState(report.getFolderId());
        Aggregation current = aggregate(report.getFolderId(), report.windowFrom(history),
                report.getCompletedAt());
        Optional<Aggregation> previous = history.stream()
                .filter(past -> past.getCycleNo() == report.getCycleNo() - 1 && !past.isInProgress())
                .findFirst()
                .map(past -> aggregate(past.getFolderId(), past.windowFrom(history), past.getCompletedAt()));

        if (report.getReadAt() == null) {
            folderReportRepository.save(report.markRead(Instant.now()));
        }
        // TEASER 는 상단(정답률·지난 회독 대비)만 — 습관·주제·문항은 아예 보내지 않는다(클라 블러만으로는 응답을 열어 우회 가능)
        RegenerationAccessPolicy.Decision regeneration = regenerationPolicy.decide(memberId, report, history,
                regenState, FolderReportQueryReader.hasWeakConcept(current.lastByQuiz().values()));
        ReportAccessPolicy.Decision decision = accessPolicy.decide(memberId, reportId);
        if (decision.access() == ReportAccess.TEASER) {
            return teaserResponse(report, folder, current, previous, decision.trialAvailable(),
                    regeneration);
        }
        return buildResponse(report, folder, current, previous, regeneration);
    }

    /**
     * 무료 1회 체험 — 이 리포트를 체험으로 기록하고 전체(FULL) 상세를 돌려준다. 회원당 한 번.
     * 프리미엄은 기록 없이 상세만(체험을 아껴 둔다), 같은 리포트로 다시 부르면 그대로 상세(재시도 안전).
     * 이미 다른 리포트에 썼으면 409 — 동시에 두 리포트로 부르면 PK 충돌로 하나만 남고 나머지는 409.
     */
    @Transactional
    public FolderReportDetailResponse startFreeTrial(String memberId, String reportId) {
        findOwnedCompleted(memberId, reportId);
        if (!accessPolicy.isPremium(memberId)) {
            freeTrialRepository.claim(memberId, reportId, Instant.now());
            String trialReportId = freeTrialRepository.findReportId(memberId).orElseThrow();
            if (!trialReportId.equals(reportId)) {
                throw new ReportFreeTrialUsedException(reportId);
            }
        }
        return detail(memberId, reportId);
    }

    /** 리포트 존재·소유·완료 확인. 삭제된 폴더의 리포트는 404. */
    @Transactional(readOnly = true)
    public FolderReport findOwnedCompleted(String memberId, String reportId) {
        return findOwnedCompletedWithFolder(memberId, reportId).report();
    }

    /** 확인에 읽은 폴더도 함께 — 호출 측이 폴더를 다시 읽지 않게 한다. 폴더는 lazy 컬렉션을 매핑하므로 트랜잭션 안에서 부른다. */
    @Transactional(readOnly = true)
    public OwnedReport findOwnedCompletedWithFolder(String memberId, String reportId) {
        FolderReport report = folderReportRepository.findById(reportId)
                .orElseThrow(() -> new FolderReportNotFoundException(reportId));
        QuizFolder folder = quizFolderRepository.findById(report.getFolderId())
                .orElseThrow(() -> new FolderReportNotFoundException(reportId));
        if (!folder.isOwnedBy(memberId)) {
            throw new FolderReportAccessDeniedException(reportId);
        }
        if (report.isInProgress()) {
            throw new FolderReportNotFoundException(reportId);
        }
        return new OwnedReport(report, folder);
    }

    public record OwnedReport(FolderReport report, QuizFolder folder) {
    }

    // --- 집계 ---

    /** 기간 내 퀴즈별 마지막 풀이와 풀이한 날짜 묶음. */
    private record Aggregation(Map<String, SolvedQuizRow> lastByQuiz, Map<LocalDate, Long> solvedByDay,
                               int totalCount, int correctCount, Map<String, int[]> byTopic) {

        int solvedDays() {
            return solvedByDay.size();
        }
    }

    // from 은 FolderReport.windowFrom(history)(exclusive) — 첫 회독은 하한 없음, 이후는 직전 완료 시각(재생성 스냅샷 반영)
    private Aggregation aggregate(String folderId, Instant from, Instant to) {
        List<SolvedQuizRow> rows = reader.solvedInWindow(folderId, from, to);
        Map<String, SolvedQuizRow> lastByQuiz = FolderReportQueryReader.lastByQuiz(rows);

        Map<LocalDate, Long> solvedByDay = rows.stream()
                .collect(Collectors.groupingBy(row -> LocalDate.ofInstant(row.reviewedAt(), USER_ZONE),
                        Collectors.counting()));

        // 주제별 [맞춘 수, 전체 수] — topicId null(V18 이전 퀴즈)은 한 묶음으로 둔다.
        Map<String, int[]> byTopic = new LinkedHashMap<>();
        int correct = 0;
        for (SolvedQuizRow row : lastByQuiz.values()) {
            int[] stat = byTopic.computeIfAbsent(row.topicId() == null ? "" : row.topicId(), k -> new int[2]);
            stat[1]++;
            if (isCorrect(row)) {
                stat[0]++;
                correct++;
            }
        }
        return new Aggregation(lastByQuiz, solvedByDay, lastByQuiz.size(), correct, byTopic);
    }

    private static boolean isCorrect(SolvedQuizRow row) {
        return "GOOD".equals(row.grade()) || "EASY".equals(row.grade());
    }

    // --- 응답 조립 ---

    private static FolderReportDetailResponse teaserResponse(FolderReport report, QuizFolder folder,
                                                             Aggregation current, Optional<Aggregation> previous,
                                                             boolean trialAvailable,
                                                             RegenerationAccessPolicy.Decision regeneration) {
        return new FolderReportDetailResponse(report.getId(), folder.getId(), folder.getName(),
                report.getCycleNo(), report.getPeriodStart(), report.getCompletedAt(), report.getReadAt(),
                ReportAccess.TEASER.name(), trialAvailable, current.totalCount(), current.correctCount(),
                null, List.of(), List.of(), previousCycle(report, previous),
                regeneration.status().name(), regeneration.activeJobId());
    }

    private static FolderReportDetailResponse.PreviousCycle previousCycle(FolderReport report,
                                                                          Optional<Aggregation> previous) {
        return previous.map(p -> new FolderReportDetailResponse.PreviousCycle(
                report.getCycleNo() - 1, p.totalCount(), p.correctCount())).orElse(null);
    }

    private FolderReportDetailResponse buildResponse(FolderReport report, QuizFolder folder,
                                                     Aggregation current, Optional<Aggregation> previous,
                                                     RegenerationAccessPolicy.Decision regeneration) {
        Map<String, String> topicTitles = topicRepository.findAllByFolderId(folder.getId()).stream()
                .collect(Collectors.toMap(Topic::getId, Topic::getTitle));

        List<FolderReportDetailResponse.TopicStat> topics = current.byTopic().entrySet().stream()
                .map(entry -> {
                    String topicId = entry.getKey().isEmpty() ? null : entry.getKey();
                    int[] prev = previous.map(p -> p.byTopic().get(entry.getKey())).orElse(null);
                    return new FolderReportDetailResponse.TopicStat(topicId,
                            topicId == null ? null : topicTitles.get(topicId),
                            entry.getValue()[1], entry.getValue()[0],
                            prev == null ? null : prev[1], prev == null ? null : prev[0]);
                })
                .sorted(Comparator
                        .comparingDouble((FolderReportDetailResponse.TopicStat stat) ->
                                stat.totalCount() == 0 ? 1.0 : (double) stat.correctCount() / stat.totalCount())
                        .thenComparing(stat -> Objects.requireNonNullElse(stat.title(), "")))
                .toList();

        List<FolderReportDetailResponse.QuizResult> quizResults = buildQuizResults(folder.getId(), current, topics);

        LocalDate firstDay = LocalDate.ofInstant(report.getPeriodStart(), USER_ZONE);
        int periodDays = (int) ChronoUnit.DAYS.between(
                firstDay, LocalDate.ofInstant(report.getCompletedAt(), USER_ZONE)) + 1;
        List<FolderReportDetailResponse.Day> days = firstDay.datesUntil(firstDay.plusDays(periodDays))
                .map(date -> new FolderReportDetailResponse.Day(date,
                        current.solvedByDay().getOrDefault(date, 0L).intValue()))
                .toList();

        return new FolderReportDetailResponse(report.getId(), folder.getId(), folder.getName(),
                report.getCycleNo(), report.getPeriodStart(), report.getCompletedAt(), report.getReadAt(),
                ReportAccess.FULL.name(), false, current.totalCount(), current.correctCount(),
                new FolderReportDetailResponse.Habit(current.solvedDays(), periodDays, days),
                topics, quizResults, previousCycle(report, previous),
                regeneration.status().name(), regeneration.activeJobId());
    }

    // 전체 퀴즈 결과 — 주제 상세의 전체/틀린 탭 재료. 주제 막대와 같은 순서(정답률 낮은 주제 먼저),
    // 정오답은 correct 플래그로 구분해 클라이언트가 필터한다.
    private List<FolderReportDetailResponse.QuizResult> buildQuizResults(
            String folderId, Aggregation current, List<FolderReportDetailResponse.TopicStat> sortedTopics) {
        List<SolvedQuizRow> solved = List.copyOf(current.lastByQuiz().values());
        if (solved.isEmpty()) {
            return List.of();
        }

        List<String> topicIds = topicRepository.findAllByFolderId(folderId).stream().map(Topic::getId).toList();
        Map<String, Concept> conceptsById = conceptRepository.findAllByTopicIdIn(topicIds).stream()
                .collect(Collectors.toMap(Concept::getId, Function.identity()));
        Map<String, List<String>> choices = reader.choicesOf(solved.stream().map(SolvedQuizRow::quizId).toList());

        Map<String, Integer> topicRank = new LinkedHashMap<>();
        for (int i = 0; i < sortedTopics.size(); i++) {
            topicRank.put(sortedTopics.get(i).topicId() == null ? "" : sortedTopics.get(i).topicId(), i);
        }
        return solved.stream()
                .sorted(Comparator
                        .comparingInt((SolvedQuizRow row) ->
                                topicRank.getOrDefault(row.topicId() == null ? "" : row.topicId(), Integer.MAX_VALUE))
                        .thenComparing(SolvedQuizRow::question))
                .map(row -> {
                    Concept concept = row.conceptId() == null ? null : conceptsById.get(row.conceptId());
                    return new FolderReportDetailResponse.QuizResult(
                            row.topicId(),
                            concept == null ? null : concept.getId(),
                            concept == null ? null : concept.getName(),
                            concept == null ? null : concept.getDefinition(),
                            row.quizId(), row.question(),
                            choices.getOrDefault(row.quizId(), List.of()),
                            row.answerNumber(), row.selectedChoice(), isCorrect(row), row.evidenceSentence(),
                            row.evidencePages(), row.sourceName());
                })
                .toList();
    }
}
