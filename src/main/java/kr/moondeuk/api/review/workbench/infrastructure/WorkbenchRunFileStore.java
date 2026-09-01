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

    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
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
}
