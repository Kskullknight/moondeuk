package kr.moondeuk.api.review.workbench.infrastructure;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import kr.moondeuk.api.review.workbench.api.dto.StagedRunResponse;
import kr.moondeuk.api.review.workbench.domain.staged.StagedRun;
import lombok.extern.slf4j.Slf4j;

// 단계 파이프라인 실행을 <outputDir>/staged-<runId>.json 으로 남긴다 — 결과 보관은 파일뿐(DB 없음), 형태는 API 응답과 동일.
// 기존 워크벤치 실행(<runId>.json)과 접두사로 구분한다. 읽기는 모르는 필드를 무시해 필드가 늘기 전 파일도 열 수 있게 한다.
@Slf4j
@Component
public class StagedRunFileStore {

    private static final String PREFIX = "staged-";

    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final Path outputDir;

    public StagedRunFileStore(@Value("${app.workbench.output-dir:./workbench/runs}") String outputDir) {
        this.outputDir = Path.of(outputDir);
    }

    public Path save(StagedRun run) {
        Path target = outputDir.resolve(PREFIX + run.runId() + ".json");
        try {
            Files.createDirectories(outputDir);
            Files.writeString(target, objectMapper.writeValueAsString(StagedRunResponse.from(run)),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("단계 파이프라인 실행 저장 실패: " + target, e);
        }
        log.info("단계 파이프라인 실행 저장 [runId={}, path={}]", run.runId(), target);
        return target;
    }

    // runId 는 파일명으로 쓰이므로 경로 구분자·상위 이동이 들어오면 거부. 파일이 없으면 empty, 깨졌으면 예외
    public Optional<StagedRun> load(String runId) {
        if (runId == null || runId.isBlank() || !runId.matches("[A-Za-z0-9_-]+")) {
            return Optional.empty();
        }
        Path source = outputDir.resolve(PREFIX + runId + ".json");
        if (!Files.isRegularFile(source)) {
            return Optional.empty();
        }
        try {
            StagedRunResponse response = objectMapper.readValue(Files.readString(source, StandardCharsets.UTF_8),
                    StagedRunResponse.class);
            return Optional.of(response.toRun());
        } catch (IOException e) {
            throw new UncheckedIOException("단계 파이프라인 실행 읽기 실패: " + source, e);
        }
    }
}
