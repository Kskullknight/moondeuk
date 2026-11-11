package kr.moondeuk.api.review.report.application;

import kr.moondeuk.api.review.quiz.application.FolderCycleProgressReader;
import kr.moondeuk.api.review.quiz.application.dto.FolderCycleProgress;
import kr.moondeuk.api.review.report.domain.FolderReport;
import kr.moondeuk.api.review.report.domain.FolderReportRepository;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader;
import kr.moondeuk.api.review.report.repository.FolderReportQueryReader.LastCycleSolve;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

// 폴더 목록의 회독 진척(DEV-682). 창은 회독 완료 판정(FolderReportTracker)과 같은 FolderReport.currentCycle,
// 분자도 판정과 같은 기준(삭제 안 된 퀴즈의 회독 풀이, 하한 exclusive)이라 cycleSolvedCount = 퀴즈 수가 곧 완료다.
// 폴더 수와 무관하게 쿼리 4번 — 리포트 기록·재생성 시각·퀴즈별 마지막 회독 풀이·폴더별 마지막 풀이.
@Service
public class FolderCycleProgressService implements FolderCycleProgressReader {

    private final FolderReportRepository folderReportRepository;
    private final FolderReportQueryReader reader;

    public FolderCycleProgressService(FolderReportRepository folderReportRepository, FolderReportQueryReader reader) {
        this.folderReportRepository = folderReportRepository;
        this.reader = reader;
    }

    @Override
    public Map<String, FolderCycleProgress> progressOf(Collection<String> folderIds) {
        Map<String, List<FolderReport>> historyByFolder = folderReportRepository.findAllByFolderIdIn(folderIds)
                .stream().collect(Collectors.groupingBy(FolderReport::getFolderId));
        Map<String, Instant> regeneratedAtByFolder = reader.regeneratedAtByFolder(folderIds);
        Map<String, List<LastCycleSolve>> solvesByFolder = reader.lastCycleSolvesByQuiz(folderIds).stream()
                .collect(Collectors.groupingBy(LastCycleSolve::folderId));
        Map<String, Instant> lastSolvedAtByFolder = reader.lastSolvedAtByFolder(folderIds);

        return folderIds.stream().distinct().collect(Collectors.toMap(Function.identity(), folderId -> {
            FolderReport.CurrentCycle cycle = FolderReport.currentCycle(
                    historyByFolder.getOrDefault(folderId, List.of()), regeneratedAtByFolder.get(folderId));
            int solvedCount = (int) solvesByFolder.getOrDefault(folderId, List.of()).stream()
                    .filter(solve -> solve.lastSolvedAt().isAfter(cycle.windowFrom()))
                    .count();
            return new FolderCycleProgress(cycle.cycleNo(), solvedCount, lastSolvedAtByFolder.get(folderId));
        }));
    }

    // 폴더 큐의 solvedInCycle — 분자(cycleSolvedCount)를 세던 퀴즈 집합을 그대로 낸다. 클라가 로컬 회독 진행을
    // 잃어도(로그아웃·재설치·기기 교차) 서버 기록으로 이어풀기를 복원하기 위한 것.
    @Override
    public Set<String> solvedQuizIdsInCycle(String folderId) {
        List<String> folderIds = List.of(folderId);
        FolderReport.CurrentCycle cycle = FolderReport.currentCycle(
                folderReportRepository.findAllByFolderIdIn(folderIds),
                reader.regeneratedAtByFolder(folderIds).get(folderId));
        return reader.lastCycleSolvesByQuiz(folderIds).stream()
                .filter(solve -> solve.lastSolvedAt().isAfter(cycle.windowFrom()))
                .map(LastCycleSolve::quizId)
                .collect(Collectors.toSet());
    }
}
