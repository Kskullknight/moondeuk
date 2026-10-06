package kr.moondeuk.api.review.workbench.application.pipeline;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration;
import kr.moondeuk.api.review.generation.application.cluster.ClusterGeneration.ClusterQuizzes;
import kr.moondeuk.api.review.generation.application.cluster.ClusterOptions;
import kr.moondeuk.api.review.generation.application.cluster.ClusterQuizGenerator;
import kr.moondeuk.api.review.generation.application.dto.LlmCallRecord;
import kr.moondeuk.api.review.generation.infrastructure.ai.splitter.chunk.Chunk;
import kr.moondeuk.api.review.workbench.domain.PipelineResult;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.GeneratedQuiz;
import kr.moondeuk.api.review.workbench.domain.PipelineResult.Group;
import kr.moondeuk.api.review.workbench.domain.Provenance;

// 워크벤치 cluster 파이프라인 — 실행기는 운영과 같은 ClusterQuizGenerator(DEV-422). 여기서는 슬롯 옵션을 ClusterOptions 로
// 옮기고 결과를 PipelineResult(출처·그룹·호출·meta)로 펼치는 일만 한다. meta 키는 UI 계약이라 그대로 유지한다.
@Component
public class ClusterPipeline implements QuizPipeline {

    private final ClusterQuizGenerator generator;

    public ClusterPipeline(ClusterQuizGenerator generator) {
        this.generator = generator;
    }

    @Override
    public String id() {
        return "cluster";
    }

    @Override
    public PipelineResult run(List<Chunk> chunks, PipelineContext context) {
        Double resolution = context.doubleOptionOrNull("leidenResolution");
        ClusterOptions options = new ClusterOptions(
                context.stringOption("kMethod", "concepts"),
                Math.max(1, context.intOption("quizzesPerCluster", 1)),
                context.boolOption("injectLearningGoal", true),
                Math.max(1, context.intOption("leidenNeighbors", 10)),
                resolution == null ? 1.0 : resolution,
                context.totalBudget(), context.generationModel(), context.conceptModel(), context.summaryModel());
        ClusterGeneration generation = generator.generate(chunks, context.chunkEmbeddings(), options);

        List<GeneratedQuiz> quizzes = new ArrayList<>();
        List<Group> groups = new ArrayList<>();
        List<LlmCallRecord> steps = new ArrayList<>(generation.contextCalls());
        for (ClusterQuizzes cluster : generation.clusters()) {
            Provenance provenance = Provenance.scattered(cluster.members());
            cluster.quizzes().forEach(q -> quizzes.add(
                    new GeneratedQuiz(q.question(), q.answer(), q.choices(), provenance)));
            groups.add(new Group(cluster.index(), provenance.chunkStart(), provenance.chunkEnd(), 0, null,
                    cluster.planned(), cluster.quizzes().size(), cluster.members()));
            steps.add(cluster.call());
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("learningGoal", generation.learningGoal());
        meta.put("learningGoalSource", generation.learningGoalSource());
        if (generation.learningGoalSource().equals("extract")) {
            meta.put("concepts", generation.concepts());
            meta.put("conceptCount", generation.concepts().size());
        }
        meta.put("kMethod", generation.kMethod());
        meta.put("k", generation.k());
        meta.put("kSource", generation.kSource());
        meta.put("dendrogramK", generation.dendrogramK());
        meta.put("mergeDistances", generation.mergeDistances());
        meta.putAll(generation.methodMeta());
        meta.put("quizzesPerCluster", generation.quizzesPerCluster());
        meta.put("injectLearningGoal", generation.injectLearningGoal());
        meta.put("plannedCounts", generation.clusters().stream().map(ClusterQuizzes::planned).toList());
        meta.put("clusters", generation.clusterMembers());
        meta.put("emptyClusters", generation.emptyClusterIndexes());
        return new PipelineResult(quizzes, groups, steps, meta);
    }
}
