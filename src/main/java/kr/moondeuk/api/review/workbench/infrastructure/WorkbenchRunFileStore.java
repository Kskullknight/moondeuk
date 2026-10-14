package kr.moondeuk.api.review.workbench.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import kr.moondeuk.api.review.workbench.api.dto.WorkbenchRunResponse;
import kr.moondeuk.api.review.workbench.domain.WorkbenchRun;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

// 완료된 실행을 <outputDir>/<runId>.json으로 남긴다 — 결과 보관은 파일뿐(DB 없음). 형태는 API 응답과 동일.
// ObjectMapper는 S3PdfSliceStore와 같이 직접 생성 — 단순 레코드 직렬화라 기본 설정으로 충분하다.
@Slf4j
@Component
public class WorkbenchRunFileStore {

    // 읽기는 모르는 필드를 무시한다 — 필드가 늘기 전(memberId·conceptIndex 추가 전) 저장된 파일도 열 수 있게
    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
            .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final Path outputDir;

    public WorkbenchRunFileStore(@Value("${app.workbench.output-dir:./workbench/runs}") String outputDir) {
        this.outputDir = Path.of(outputDir);
    }

    public Path save(WorkbenchRun run) {
        Path target = outputDir.resolve(run.runId() + ".json");
        try {
            Files.createDirectories(outputDir);
            Files.writeString(target, objectMapper.writeValueAsString(WorkbenchRunResponse.from(run)),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("워크벤치 실행 저장 실패: " + target, e);
        }
        log.info("워크벤치 실행 저장 [runId={}, path={}]", run.runId(), target);
        return target;
    }

    // 저장된 실행을 다시 읽는다(개념 실험 — 앱 재기동 뒤에도 지난 실행을 열어 채점). 파일이 없으면 empty, 깨졌으면 예외.
    // runId 는 파일명으로 쓰이므로 경로 구분자·상위 이동이 들어오면 거부한다
    public java.util.Optional<WorkbenchRun> load(String runId) {
        if (runId == null || runId.isBlank() || !runId.matches("[A-Za-z0-9_-]+")) {
            return java.util.Optional.empty();
        }
        Path source = outputDir.resolve(runId + ".json");
        if (!Files.isRegularFile(source)) {
            return java.util.Optional.empty();
        }
        try {
            WorkbenchRunResponse response = objectMapper.readValue(Files.readString(source, StandardCharsets.UTF_8),
                    WorkbenchRunResponse.class);
            return java.util.Optional.of(response.toRun());
        } catch (IOException e) {
            throw new UncheckedIOException("워크벤치 실행 읽기 실패: " + source, e);
        }
    }
}
