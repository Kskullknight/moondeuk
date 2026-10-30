package kr.moondeuk.api.review.workbench.infrastructure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import lombok.extern.slf4j.Slf4j;

// 트랙 비교(DEV-630)용 전사·청킹 캐시 — <outputDir>/track-cache/<fileId>-<key>.json. 같은 파일을 다시 비교할 때 전사(LLM)와
// 문장 임베딩(Titan)을 다시 하지 않는다. key 는 결과를 바꾸는 입력(전사 모델·창·겹침·전사 프롬프트 2종·청킹 옵션)의 해시라
// 그중 하나라도 바뀌면 미스다. best-effort: 읽기·쓰기 실패와 경로 문자가 든 파일 ID 는 경고만 남기고 캐시 없이 진행한다.
@Slf4j
@Component
public class TrackCompareChunkCache {

    private static final String DIR = "track-cache";
    private static final String SAFE_ID = "[A-Za-z0-9_-]+";

    private final ObjectMapper objectMapper = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final Path dir;

    public TrackCompareChunkCache(@Value("${app.workbench.output-dir:./workbench/runs}") String outputDir) {
        this.dir = Path.of(outputDir).resolve(DIR);
    }

    // sourceText 는 청킹 전 원문(쪽 구분자 포함), chunks 는 청킹 결과 — 청크마다 근거 쪽수를 찾을 문장(쪽 라벨 포함)을 함께 둔다
    public record CachedChunks(String sourceText, List<CachedChunk> chunks) {
        public CachedChunks {
            chunks = List.copyOf(chunks);
        }
    }

    public record CachedChunk(int index, String text, List<Fragment> sentences) {
        public CachedChunk {
            sentences = List.copyOf(sentences);
        }
    }

    public Optional<CachedChunks> load(String fileId, String key) {
        Path file = fileOf(fileId, key);
        if (file == null || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(Files.readString(file, StandardCharsets.UTF_8), CachedChunks.class));
        } catch (IOException | RuntimeException e) {
            log.warn("트랙 비교 청킹 캐시 읽기 실패, 미스로 처리 [file={}, path={}]", fileId, file, e);
            return Optional.empty();
        }
    }

    public void save(String fileId, String key, CachedChunks value) {
        Path file = fileOf(fileId, key);
        if (file == null) {
            log.warn("트랙 비교 청킹 캐시 저장 건너뜀 — 파일 ID 형식 [file={}]", fileId);
            return;
        }
        try {
            Files.createDirectories(dir);
            Files.writeString(file, objectMapper.writeValueAsString(value), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            log.warn("트랙 비교 청킹 캐시 저장 실패, 무시하고 계속 [file={}, path={}]", fileId, file, e);
        }
    }

    // 청크 뒤 단계(개념 상한·문항 수 등)는 넣지 않는다 — 전사·청킹 결과를 바꾸지 않기 때문
    public static String keyOf(String transcribeModelId, StagedOptions options, StagedPrompts prompts) {
        String material = String.join("\u0000", String.valueOf(transcribeModelId),
                String.valueOf(options.pagesPerWindow()), String.valueOf(options.overlapPages()),
                String.valueOf(prompts.transcribeSystem()), String.valueOf(prompts.transcribeUser()),
                options.chunk().toString());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Path fileOf(String fileId, String key) {
        if (fileId == null || key == null || !fileId.matches(SAFE_ID) || !key.matches(SAFE_ID)) {
            return null;
        }
        return dir.resolve(fileId + "-" + key + ".json");
    }
}
