package kr.moondeuk.api.review.workbench.infrastructure;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.workbench.domain.staged.TrackCompareRun;
import lombok.extern.slf4j.Slf4j;

// 트랙 비교 실행을 <outputDir>/track-compare-<runId>.json 으로 남긴다(DEV-630) — 결과 보관은 파일뿐(DB 없음). 도메인 레코드를 그대로
// 쓴다(소유자 확인에 memberId 가 필요). 읽기는 모르는 필드를 무시하고, 목록은 깨진 파일을 건너뛴다.
@Slf4j
@Component
public class TrackCompareRunFileStore {

    private static final String PREFIX = "track-compare-";
    private static final String SUFFIX = ".json";

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final Path outputDir;

    public TrackCompareRunFileStore(@Value("${app.workbench.output-dir:./workbench/runs}") String outputDir) {
        this.outputDir = Path.of(outputDir);
    }

    public Path save(TrackCompareRun run) {
        Path target = outputDir.resolve(PREFIX + run.runId() + SUFFIX);
        try {
            Files.createDirectories(outputDir);
            Files.writeString(target, objectMapper.writeValueAsString(run), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("트랙 비교 실행 저장 실패: " + target, e);
        }
        log.info("트랙 비교 실행 저장 [runId={}, path={}]", run.runId(), target);
        return target;
    }

    // runId 는 파일명으로 쓰이므로 경로 구분자·상위 이동이 들어오면 거부. 파일이 없으면 empty, 깨졌으면 예외
    public Optional<TrackCompareRun> load(String runId) {
        if (runId == null || runId.isBlank() || !runId.matches("[A-Za-z0-9_-]+")) {
            return Optional.empty();
        }
        Path source = outputDir.resolve(PREFIX + runId + SUFFIX);
        if (!Files.isRegularFile(source)) {
            return Optional.empty();
        }
        return Optional.of(read(source));
    }

    // 회원의 실행을 최신순으로 limit 개 — 콘솔 목록용. 읽을 수 없는 파일은 경고만 남기고 건너뛴다
    public List<TrackCompareRun> list(String memberId, int limit) {
        if (!Files.isDirectory(outputDir)) {
            return List.of();
        }
        List<TrackCompareRun> runs = new ArrayList<>();
        try (Stream<Path> files = Files.list(outputDir)) {
            for (Path file : files.filter(f -> f.getFileName().toString().startsWith(PREFIX)).toList()) {
                try {
                    TrackCompareRun run = read(file);
                    if (run.isOwnedBy(memberId)) {
                        runs.add(run);
                    }
                } catch (RuntimeException e) {
                    log.warn("트랙 비교 실행 파일 읽기 실패, 목록에서 제외 [path={}]", file, e);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("트랙 비교 실행 목록 실패: " + outputDir, e);
        }
        return runs.stream()
                .sorted(Comparator.comparing(TrackCompareRun::createdAt).reversed())
                .limit(limit)
                .toList();
    }

    private TrackCompareRun read(Path source) {
        try {
            return objectMapper.readValue(Files.readString(source, StandardCharsets.UTF_8), TrackCompareRun.class);
        } catch (IOException e) {
            throw new UncheckedIOException("트랙 비교 실행 읽기 실패: " + source, e);
        }
    }
}
