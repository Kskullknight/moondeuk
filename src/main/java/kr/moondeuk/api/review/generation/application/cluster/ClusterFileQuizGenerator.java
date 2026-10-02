package kr.moondeuk.api.review.generation.application.cluster;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.infrastructure.ai.EmbeddingClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.FileSplitterFactory;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.exception.NoValidQuizException;
import lombok.extern.slf4j.Slf4j;

// 운영 CLUSTER 경로(DEV-422): 콘텐츠(md·txt) → 청킹(min 500) → 임베딩(지연·1회) → 클러스터 생성 → 병합·예산 절단.
// 청크가 minChunks 보다 적은 짧은 노트는 클러스터링 대신 통째(v4 프롬프트) 생성으로 돌린다 — k≤1 이면 1문항으로 끝나기 때문.
// 노션 이미지는 텍스트 경로라 첨부하지 않는다(이미지→텍스트 정규화는 후속 티켓). 실패는 예외 그대로 — 파일 단위 실패 정책은 호출자.
// 문서 전체는 요청 시점 토큰 게이트(LLM_MAX_INPUT_TOKENS)를 통과한 것만 오고, 개념 추출 상한도 같은 값이라 여기서 넘치지 않는다.
@Slf4j
@Component
public class ClusterFileQuizGenerator {

    private final FileSplitterFactory splitterFactory;
    private final EmbeddingClient embeddingClient;
    private final LlmClient llmClient;
    private final ClusterQuizGenerator clusterGenerator;
    private final int totalBudget;
    private final int splitMinChars;
    private final int minChunks;
    private final String generationModelId;
    private final String summaryModelId;

    public ClusterFileQuizGenerator(FileSplitterFactory splitterFactory,
                                    EmbeddingClient embeddingClient,
                                    LlmClient llmClient,
                                    ClusterQuizGenerator clusterGenerator,
                                    @Value("${app.review.generation.cluster.total-budget}") int totalBudget,
                                    @Value("${app.review.generation.cluster.split-min-chars}") int splitMinChars,
                                    @Value("${app.review.generation.cluster.min-chunks:3}") int minChunks,
                                    @Value("${app.review.generation.cluster.generation-model-id}")
                                    String generationModelId,
                                    @Value("${app.review.generation.cluster.summary-model-id}") String summaryModelId) {
        if (totalBudget < 1 || splitMinChars < 1 || minChunks < 1) {
            throw new IllegalArgumentException("cluster 설정이 잘못됨: budget=" + totalBudget + ", splitMin=" + splitMinChars
                    + ", minChunks=" + minChunks);
        }
        this.splitterFactory = splitterFactory;
        this.embeddingClient = embeddingClient;
        this.llmClient = llmClient;
        this.clusterGenerator = clusterGenerator;
        this.totalBudget = totalBudget;
        this.splitMinChars = splitMinChars;
        this.minChunks = minChunks;
        // 운영 생성·개념 추출 모델(DEV-590) — 비우면 null 로 두어 Bedrock 기본 모델(모델 미지정 오버로드)을 쓴다
        this.generationModelId = generationModelId == null || generationModelId.isBlank() ? null
                : generationModelId.strip();
        this.summaryModelId = summaryModelId;
    }

    public List<QuizCommand> generate(Content content) {
        List<Chunk> chunks = splitterFactory.create(content.getFileType(), splitMinChars, null, null)
                .splitFile(content);
        return generateFromChunks(content, chunks);
    }

    // 청킹이 이미 끝난 청크로 바로 이어간다 — PDF_TRANSCRIBE 경로(PdfTranscribeQuizGenerator)는 텍스트 변환 단계에서
    // 페이지 창 하나를 청크 하나로 만들어 넘기므로 여기서 다시 splitterFactory로 분할하지 않는다(DEV-422).
    public List<QuizCommand> generateFromChunks(Content content, List<Chunk> chunks) {
        if (chunks.isEmpty()) {
            throw new EmptyQuizSourceException();
        }
        if (chunks.size() < minChunks) {
            return generateWhole(content, chunks);
        }
        String kMethod = "concepts";
        Supplier<List<float[]>> embeddings = memoize(
                () -> embeddingClient.embedAll(chunks.stream().map(Chunk::getText).toList()));
        ClusterGeneration generation = clusterGenerator.generate(chunks, embeddings,
                ClusterOptions.production(totalBudget, kMethod, generationModelId, summaryModelId));
        List<QuizCommand> all = generation.allQuizzes();
        log.info("클러스터 생성 완료 [content={}, chunks={}, kMethod={}, k={}, quizzes={}, empty={}]",
                content.getId(), chunks.size(), kMethod, generation.k(), all.size(),
                generation.emptyClusterIndexes().size());
        if (all.isEmpty()) {
            throw new NoValidQuizException();
        }
        return all.size() > totalBudget ? List.copyOf(all.subList(0, totalBudget)) : all;
    }

    // 짧은 노트(청크 minChunks 미만)는 클러스터링해도 k≤1 이라 1문항으로 끝난다 — 청크를 이어 붙여 v4 프롬프트로
    // 통째 생성한다(상한 20은 v4 sanitize 가 지킨다). 예산 절단 없이 그대로 돌려준다 — v4 경로와 같은 결과다.
    private List<QuizCommand> generateWhole(Content content, List<Chunk> chunks) {
        String joined = chunks.stream().map(Chunk::getText).collect(Collectors.joining("\n\n"));
        // 생성 모델 설정이 있으면 모델 지정 오버로드(키워드 지시 없음)로 — SdkBedrockLlmClient 의 3-인자 오버로드는 null 폴백이 없어 분기한다
        List<QuizCommand> quizzes = generationModelId == null
                ? llmClient.generateQuizCommandsFromMarkdown(joined)
                : llmClient.generateQuizCommandsFromMarkdown(generationModelId, joined, null);
        log.info("짧은 문서는 클러스터링 없이 통째 생성 [content={}, chunks={}, minChunks={}, quizzes={}]",
                content.getId(), chunks.size(), minChunks, quizzes.size());
        return quizzes;
    }

    // 개념 추출(ClusterQuizGenerator 내부)이 먼저 실패하면 임베딩 비용을 내지 않도록 지연 계산 — 한 번 계산하면 재사용.
    // 여러 스레드에서 불릴 수 있으므로 updateAndGet 으로 원자적으로 — 임베딩을 두 번 계산(과금)하지 않는다.
    private static <T> Supplier<T> memoize(Supplier<T> supplier) {
        AtomicReference<T> holder = new AtomicReference<>();
        return () -> holder.updateAndGet(value -> value != null ? value : supplier.get());
    }
}
