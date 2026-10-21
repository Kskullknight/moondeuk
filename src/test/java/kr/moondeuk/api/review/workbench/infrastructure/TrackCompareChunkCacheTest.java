package kr.moondeuk.api.review.workbench.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import kr.moondeuk.api.review.generation.application.staged.StagedOptions;
import kr.moondeuk.api.review.generation.application.staged.StagedPrompts;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareChunkCache.CachedChunk;
import kr.moondeuk.api.review.workbench.infrastructure.TrackCompareChunkCache.CachedChunks;
import kr.moondeuk.api.support.StagedPromptsSupport;

// 트랙 비교용 전사·청킹 캐시(DEV-630) — 같은 파일·같은 전사/청킹 설정이면 다시 전사·임베딩하지 않는다. best-effort: 깨진 파일·
// 이상한 파일 ID 는 예외 없이 미스.
class TrackCompareChunkCacheTest {

    @TempDir
    Path tempDir;

    private final StagedPrompts prompts = StagedPromptsSupport.realDefaults().defaults();
    private final String key = TrackCompareChunkCache.keyOf("m-t", StagedOptions.defaults(), prompts);

    private static CachedChunks sample() {
        return new CachedChunks("<<<PAGE 3>>>\n프로세스는 실행 중인 프로그램이다.", List.of(
                new CachedChunk(1, "프로세스는 실행 중인 프로그램이다.",
                        List.of(new Fragment(0, 0, "p3", "프로세스는 실행 중인 프로그램이다.")))));
    }

    @Nested
    class 읽기_쓰기 {

        @Test
        void 저장한_청크를_그대로_읽는다() {
            TrackCompareChunkCache cache = new TrackCompareChunkCache(tempDir.toString());

            cache.save("file-1", key, sample());

            assertThat(cache.load("file-1", key)).contains(sample());
        }

        @Test
        void 키가_다르면_캐시_미스다() {
            TrackCompareChunkCache cache = new TrackCompareChunkCache(tempDir.toString());
            cache.save("file-1", key, sample());

            assertThat(cache.load("file-1", "other")).isEmpty();
            assertThat(cache.load("file-2", key)).isEmpty();
        }

        @Test
        void 깨진_캐시_파일은_미스로_취급한다() throws Exception {
            TrackCompareChunkCache cache = new TrackCompareChunkCache(tempDir.toString());
            cache.save("file-1", key, sample());
            try (var files = Files.walk(tempDir)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Files.writeString(file, "{깨짐");
                }
            }

            assertThat(cache.load("file-1", key)).isEmpty();
        }

        @Test
        void 파일_ID에_경로_문자가_있으면_미스다() {
            TrackCompareChunkCache cache = new TrackCompareChunkCache(tempDir.toString());

            cache.save("../x", key, sample());

            assertThat(cache.load("../x", key)).isEmpty();
            assertThat(tempDir.getParent().resolve("x-" + key + ".json")).doesNotExist();
        }
    }

    @Nested
    class 키 {

        @Test
        void 전사_모델이나_청킹_옵션이_바뀌면_키가_달라진다() {
            StagedOptions otherChunking = StagedOptions.of(null, null, 90.0, null, null, null, null, null, null, null);
            StagedOptions otherConcepts = StagedOptions.of(null, null, null, null, null, null, null, 3, null, null);

            assertThat(TrackCompareChunkCache.keyOf("m-other", StagedOptions.defaults(), prompts)).isNotEqualTo(key);
            assertThat(TrackCompareChunkCache.keyOf("m-t", otherChunking, prompts)).isNotEqualTo(key);
            // 개념 상한처럼 청크 뒤 단계 옵션은 키에 들어가지 않는다
            assertThat(TrackCompareChunkCache.keyOf("m-t", otherConcepts, prompts)).isEqualTo(key);
            assertThat(key).hasSize(16);
        }
    }
}
