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

import kr.moondeuk.api.review.workbench.api.dto.RotationRunResponse;
import kr.moondeuk.api.review.workbench.domain.rotation.RotationRun;
import lombok.extern.slf4j.Slf4j;

// 회전 판정 실행을 <outputDir>/rotation-<runId>.json 으로 남긴다 — StagedRunFileStore 와 같은 방식(형태는 API 응답과 동일,
// 읽기는 모르는 필드 무시 — 저장된 summary 는 버리고 조회 때 다시 계산한다). 쪽 이미지·보정 PDF 같은 바이너리는
// <outputDir>/rotation-<runId>/<이름> 에 둔다(JSON 폴링 응답을 가볍게 유지하려고 따로 받는다).
@Slf4j
@Component
public class RotationRunFileStore {

    private static final String PREFIX = "rotation-";

    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final Path outputDir;

    public RotationRunFileStore(@Value("${app.workbench.output-dir:./workbench/runs}") String outputDir) {
        this.outputDir = Path.of(outputDir);
    }

    public Path save(RotationRun run) {
        Path target = outputDir.resolve(PREFIX + run.runId() + ".json");
        try {
            Files.createDirectories(outputDir);
            Files.writeString(target, objectMapper.writeValueAsString(RotationRunResponse.from(run)),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("회전 판정 실행 저장 실패: " + target, e);
        }
        log.info("회전 판정 실행 저장 [runId={}, path={}]", run.runId(), target);
        return target;
    }

    public void saveAsset(String runId, String name, byte[] bytes) {
        Path target = assetPath(runId, name);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException("회전 판정 파일 저장 실패: " + target, e);
        }
    }

    public Optional<byte[]> loadAsset(String runId, String name) {
        if (!isSafe(runId) || !isSafe(name.replace(".", "_"))) {
            return Optional.empty();
        }
        Path source = assetPath(runId, name);
        if (!Files.isRegularFile(source)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readAllBytes(source));
        } catch (IOException e) {
            throw new UncheckedIOException("회전 판정 파일 읽기 실패: " + source, e);
        }
    }

    private Path assetPath(String runId, String name) {
        return outputDir.resolve(PREFIX + runId).resolve(name);
    }

    private static boolean isSafe(String value) {
        return value != null && !value.isBlank() && value.matches("[A-Za-z0-9_-]+");
    }

    // runId 는 파일명으로 쓰이므로 경로 구분자·상위 이동이 들어오면 거부. 파일이 없으면 empty, 깨졌으면 예외
    public Optional<RotationRun> load(String runId) {
        if (!isSafe(runId)) {
            return Optional.empty();
        }
        Path source = outputDir.resolve(PREFIX + runId + ".json");
        if (!Files.isRegularFile(source)) {
            return Optional.empty();
        }
        try {
            RotationRunResponse response = objectMapper.readValue(Files.readString(source, StandardCharsets.UTF_8),
                    RotationRunResponse.class);
            return Optional.of(response.toRun());
        } catch (IOException e) {
            throw new UncheckedIOException("회전 판정 실행 읽기 실패: " + source, e);
        }
    }
}
