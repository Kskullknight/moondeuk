package kr.moondeuk.api.review.generation.application;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import kr.moondeuk.api.review.reviewcard.application.ReviewCardService;
import kr.moondeuk.api.shared.analytics.PostHogAnalytics;
import kr.moondeuk.api.shared.analytics.PostHogProperties;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.cluster.ClusterFileQuizGenerator;
import kr.moondeuk.api.review.generation.application.staged.StagedProgress;
import kr.moondeuk.api.review.generation.application.staged.StagedQuizGenerator;
import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.GeneratedQuiz;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration;
import kr.moondeuk.api.review.generation.exception.ConceptExtractionEmptyException;
import kr.moondeuk.api.review.quiz.domain.Quiz;
import kr.moondeuk.api.review.quiz.domain.QuizCommand;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.domain.QuizFolderPurpose;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.generation.domain.FolderNameOrigin;
import kr.moondeuk.api.review.generation.domain.FolderNamingPolicy;
import kr.moondeuk.api.review.generation.domain.GenerationSource;
import kr.moondeuk.api.review.generation.domain.QuizGenerationFailureCode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationStatus;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;
import kr.moondeuk.api.review.generation.exception.EmptyQuizSourceException;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobProgressRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.billing.application.GenerationBillingService;
import kr.moondeuk.api.content.domain.ImageType;
import kr.moondeuk.api.content.domain.NotionImage;
import kr.moondeuk.api.content.repository.NotionImageRepository;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmConcurrencyLimiter;
import kr.moondeuk.api.review.generation.infrastructure.ai.FolderTitlePromptProvider;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmClient;
import kr.moondeuk.api.review.generation.infrastructure.ai.LlmFileTrace;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceDocument;
import kr.moondeuk.api.review.generation.infrastructure.ai.QuizSourceImage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import org.slf4j.MDC;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import kr.moondeuk.api.review.generation.domain.QuizGenerationMode;
import kr.moondeuk.api.review.generation.domain.QuizGenerationSucceededEvent;
import static org.assertj.core.groups.Tuple.tuple;

import kr.moondeuk.api.review.generation.domain.staged.ChunkOutcome.Concept;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration;
import kr.moondeuk.api.review.generation.domain.staged.StagedGeneration.TopicConcept;
import kr.moondeuk.api.review.topic.domain.ConceptRepository;
import kr.moondeuk.api.review.topic.domain.KnowledgeType;
import kr.moondeuk.api.review.topic.domain.Topic;
import kr.moondeuk.api.review.topic.domain.TopicRepository;

class QuizGenerationServiceTest {

    InMemoryJobRepository jobRepository;
    RecordingProgressRepository progressRepository;
    InMemoryFolderRepository folderRepository;
    InMemoryTopicRepository topicRepository;
    InMemoryConceptRepository conceptRepository;
    // 폴더·주제·개념 저장 호출 순서 — 퀴즈가 주제를 가리키므로 주제·개념이 폴더보다 먼저 저장돼야 한다
    List<String> saveOrder;
    InMemoryContentRepository contentRepository;
    StubLlmClient llmClient;
    InMemoryNotionImageRepository notionImageRepository;
    InMemoryReviewCardRepository reviewCardRepository;
    GenerationRouter router;
    ClusterFileQuizGenerator clusterGenerator;
    SlicedPdfQuizGenerator pdfGenerator;
    PdfTranscribeQuizGenerator pdfTranscribeGenerator;
    StagedQuizGenerator stagedGenerator;
    SimpleMeterRegistry meterRegistry;
    InMemorySpanExporter spanExporter;
    Tracer spanTracer;
    LlmFileTrace fileTrace;
    GenerationBillingService billingService;
    // 잡 결과 확장점(리그 v3) — 기본은 없음
    List<QuizGenerationHook> hooks = new ArrayList<>();
    kr.moondeuk.api.push.application.PushRescheduler pushRescheduler =
            mock(kr.moondeuk.api.push.application.PushRescheduler.class);
    QuizGenerationService generationService;

    Content content;
    QuizGenerationJob job;

    @BeforeEach
    void setUp() {
        jobRepository = new InMemoryJobRepository();
        progressRepository = new RecordingProgressRepository();
        saveOrder = new ArrayList<>();
        folderRepository = new InMemoryFolderRepository(saveOrder);
        topicRepository = new InMemoryTopicRepository(saveOrder);
        conceptRepository = new InMemoryConceptRepository(saveOrder);
        contentRepository = new InMemoryContentRepository();
        llmClient = new StubLlmClient();
        notionImageRepository = new InMemoryNotionImageRepository();
        reviewCardRepository = new InMemoryReviewCardRepository();
        router = new GenerationRouter("v4", false);
        clusterGenerator = mock(ClusterFileQuizGenerator.class);
        pdfGenerator = mock(SlicedPdfQuizGenerator.class);
        pdfTranscribeGenerator = mock(PdfTranscribeQuizGenerator.class);
        stagedGenerator = mock(StagedQuizGenerator.class);
        meterRegistry = new SimpleMeterRegistry();
        spanExporter = InMemorySpanExporter.create();
        spanTracer = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(spanExporter))
                .build()
                .get("test");
        fileTrace = new LlmFileTrace(spanTracer);
        billingService = mock(GenerationBillingService.class);
        generationService = serviceWith(new RecordingAnalytics());

        content = contentRepository.save(Content.create(
                "file-1", "member-1", "공부 노트", FileType.MD, 42L,
                "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/uuid.md"));
        job = jobRepository.save(
                QuizGenerationJob.start("member-1", "공부 노트",
                        List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()))));
    }

    // 기본은 동기 실행기 — 파일 팬아웃이 호출 스레드에서 순차로 돌아 기존 테스트가 실행 순서에 의존하지 않는다.
    // 폴더 제목 생성(DEV-567)도 기본은 비활성 — 제목 흐름은 폴더_제목_자동_생성 테스트만 켠다.
    // 완료 사건 발행 기록(DEV-634) — 서비스가 ApplicationEventPublisher 로 낸 사건을 모은다
    final List<Object> publishedEvents = new ArrayList<>();

    QuizGenerationService serviceWith(PostHogAnalytics analytics) {
        return serviceWith(new SyncTaskExecutor(), new LlmConcurrencyLimiter(8), analytics);
    }

    QuizGenerationService serviceWith(TaskExecutor executor, LlmConcurrencyLimiter limiter,
                                      PostHogAnalytics analytics) {
        return serviceWith(llmClient, executor, limiter, analytics, titleGenerator(llmClient, false));
    }

    QuizGenerationService serviceWith(LlmClient client, TaskExecutor executor, LlmConcurrencyLimiter limiter,
                                      PostHogAnalytics analytics, FolderTitleGenerator titleGenerator) {
        return serviceWith(client, executor, limiter, analytics, titleGenerator, publishedEvents::add);
    }

    QuizGenerationService serviceWith(LlmClient client, TaskExecutor executor, LlmConcurrencyLimiter limiter,
                                      PostHogAnalytics analytics, FolderTitleGenerator titleGenerator,
                                      org.springframework.context.ApplicationEventPublisher publisher) {
        return new QuizGenerationService(
                jobRepository, folderRepository, topicRepository, conceptRepository, contentRepository,
                notionImageRepository, client,
                new ReviewCardService(reviewCardRepository), analytics, billingService,
                router, clusterGenerator, pdfGenerator, pdfTranscribeGenerator, stagedGenerator, meterRegistry,
                pushRescheduler, executor, limiter, fileTrace,
                titleGenerator, MODELS, progressRepository, publisher, PROGRESS_SAVE_STEP, hooks);
    }

    // 운영 역할별 모델 — 통째 생성은 generation, 폴더 제목은 folderTitle 로 호출된다 (DEV-596)
    static final GenerationModels MODELS = new GenerationModels("gen-model", "title-model");
    // 진행률 전용 저장 간격(DEV-655) — 운영 기본값과 같은 5%p
    static final int PROGRESS_SAVE_STEP = 5;

    FolderTitleGenerator titleGenerator(LlmClient client, boolean enabled) {
        return new FolderTitleGenerator(client,
                new FolderTitlePromptProvider(
                        new ClassPathResource("prompts/folder-title-system.st"),
                        new ClassPathResource("prompts/folder-title-user.st")),
                new FolderNamingPolicy(255, "제목 없음"),
                new LlmConcurrencyLimiter(8), meterRegistry, enabled, MODELS);
    }

    // 운영과 같은 가상 스레드 실행기 — 파일 팬아웃이 실제로 병렬인지 검증할 때만 쓴다
    static TaskExecutor virtualThreads() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("test-vt-");
        executor.setVirtualThreads(true);
        return executor;
    }

    // 유효한 객관식 퀴즈 커맨드(정답 포함 보기 4개)
    private static QuizCommand mcq(String question, String answer) {
        return new QuizCommand(question, answer,
                List.of(answer, answer + "-오답1", answer + "-오답2", answer + "-오답3"));
    }

    // 생성 소요 관측(DEV-616) — 잡·파일 단위 타이머와 진행 중 잡 게이지. 그라파나 "퀴즈 생성에 걸린 시간" 패널의 원천
    @Nested
    class 생성_소요_메트릭 {

        @Test
        void 잡이_성공하면_잡_타이머와_파일_타이머가_succeeded_로_기록된다() {
            // given
            generationService = serviceWith(new RecordingAnalytics());
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then — 잡 타이머는 result·source 태그, 파일 타이머는 result·route·file_type 태그를 가진다
            Timer jobTimer = meterRegistry.find("quiz.generation.job").tag("result", "succeeded").tag("source", "file").timer();
            assertThat(jobTimer).isNotNull();
            assertThat(jobTimer.count()).isEqualTo(1);
            Timer fileTimer = meterRegistry.find("quiz.generation.file").tag("result", "succeeded").timer();
            assertThat(fileTimer).isNotNull();
            assertThat(fileTimer.count()).isEqualTo(1);
            assertThat(fileTimer.getId().getTag("route")).isNotBlank();
            assertThat(fileTimer.getId().getTag("file_type")).isNotBlank();
        }

        @Test
        void 잡이_실패하면_failed_로_기록되고_진행_중_게이지는_0으로_돌아온다() {
            // given
            generationService = serviceWith(new RecordingAnalytics());
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(job.getId());

            // then
            Timer jobTimer = meterRegistry.find("quiz.generation.job").tag("result", "failed").timer();
            assertThat(jobTimer).isNotNull();
            assertThat(jobTimer.count()).isEqualTo(1);
            Timer fileTimer = meterRegistry.find("quiz.generation.file").tag("result", "failed").timer();
            assertThat(fileTimer).isNotNull();
            assertThat(fileTimer.count()).isEqualTo(1);
            assertThat(meterRegistry.get("quiz.generation.jobs.active").gauge().value()).isZero();
        }
    }

    @Nested
    class 경로_라우팅 {

        @Test
        void cluster_모드의_md_파일은_클러스터_생성기_결과로_폴더를_만들고_LLM_통째_호출은_없다() {
            router = new GenerationRouter("cluster", false);
            generationService = serviceWith(new RecordingAnalytics());
            when(clusterGenerator.generate(any())).thenReturn(List.of(mcq("클러스터 문항", "답")));

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(llmClient.lastSource).isNull();
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes())
                    .extracting(Quiz::getQuestion).containsExactly("클러스터 문항");
        }

        @Test
        void cluster_모드의_pdf_파일은_텍스트_변환_비활성이면_슬라이스_생성기를_쓰고_소스_태깅은_유지된다() {
            router = new GenerationRouter("cluster", false);
            generationService = serviceWith(new RecordingAnalytics());
            Content pdf = contentRepository.save(Content.create("file-2", "member-1", "강의.pdf", FileType.PDF, 9L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member-1/deck.pdf"));
            QuizGenerationJob pdfJob = jobRepository.save(QuizGenerationJob.start("member-1", "강의",
                    List.of(new QuizGenerationJob.JobFile(pdf.getId(), pdf.getName()))));
            when(pdfGenerator.generate(any())).thenReturn(List.of(mcq("슬라이스 문항", "답")));

            generationService.generateAsync(pdfJob.getId());

            QuizGenerationJob saved = jobRepository.findById(pdfJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes().get(0)
                    .getSourceFileId()).isEqualTo("file-2");
            verifyNoInteractions(pdfTranscribeGenerator);
        }

        @Test
        void cluster_모드의_pdf_파일은_텍스트_변환_활성이면_텍스트_변환_생성기를_쓴다() {
            router = new GenerationRouter("cluster", true);
            generationService = serviceWith(new RecordingAnalytics());
            Content pdf = contentRepository.save(Content.create("file-2", "member-1", "강의.pdf", FileType.PDF, 9L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member-1/deck.pdf"));
            QuizGenerationJob pdfJob = jobRepository.save(QuizGenerationJob.start("member-1", "강의",
                    List.of(new QuizGenerationJob.JobFile(pdf.getId(), pdf.getName()))));
            when(pdfTranscribeGenerator.generate(any())).thenReturn(List.of(mcq("텍스트 변환 문항", "답")));

            generationService.generateAsync(pdfJob.getId());

            QuizGenerationJob saved = jobRepository.findById(pdfJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes())
                    .extracting(Quiz::getQuestion).containsExactly("텍스트 변환 문항");
            verifyNoInteractions(pdfGenerator);
        }

        @Test
        void v4_모드에서는_분할_생성기를_호출하지_않는다() {
            llmClient.commands = List.of(mcq("통째 문항", "답"));

            generationService.generateAsync(job.getId());

            verifyNoInteractions(clusterGenerator, pdfGenerator, pdfTranscribeGenerator);
            assertThat(llmClient.lastSource).isNotNull();
        }

        @Test
        void 분할_생성기_예외는_파일_실패로_기록되고_사유_코드는_기존_매핑을_따른다() {
            router = new GenerationRouter("cluster", false);
            generationService = serviceWith(new RecordingAnalytics());
            when(clusterGenerator.generate(any())).thenThrow(new EmptyQuizSourceException());

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(saved.getFailureCode()).isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
        }

        // DEV-627: staged 모드는 형식과 무관하게 단계 생성기 결과를 펼쳐 저장한다
        private StagedGeneration staged(String... questions) {
            List<GeneratedQuiz> quizzes = new ArrayList<>();
            for (int i = 0; i < questions.length; i++) {
                // 문항은 개념 1·2 를 번갈아 묻는다
                quizzes.add(new GeneratedQuiz(questions[i], "답", List.of("답", "오답1", "오답2", "오답3"), i % 2 + 1,
                        false, "근거", List.of(1), true));
            }
            return new StagedGeneration(List.of(StagedGeneration.Topic.of(1, "제목", "목표", "<<<PAGE 1>>>\n청크",
                    List.of(new Concept(1, "프로세스", "실행 중인 프로그램"), new Concept(2, "스레드", "실행 단위")),
                    quizzes)));
        }

        @Test
        void staged_저장_시_토픽의_지식_유형을_저장한다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            StagedGeneration.Topic base = staged("문항 1").topics().get(0);
            StagedGeneration.Topic rule = StagedGeneration.Topic.of(1, base.title(), "목표", base.sourceText(),
                    List.of(new Concept(1, "프로세스", "실행 중인 프로그램")), base.quizzes(), KnowledgeType.RULE);
            when(stagedGenerator.generate(any(), any())).thenReturn(new StagedGeneration(List.of(rule)));

            generationService.generateAsync(job.getId());

            assertThat(topicRepository.saved).singleElement()
                    .satisfies(topic -> assertThat(topic.getKnowledgeType()).isEqualTo(KnowledgeType.RULE));
        }

        @Test
        void staged_모드는_주제와_개념을_폴더_ID로_저장하고_퀴즈가_그것을_가리킨다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            StagedGeneration generation = staged("문항 1", "문항 2");
            when(stagedGenerator.generate(any(), any())).thenReturn(generation);

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            StagedGeneration.Topic expected = generation.topics().get(0);
            // 주제 — 생성기가 미리 정한 ID 그대로, 폴더·파일·순서·제목·원문, 지식 유형은 생성기가 정하지 않으면 FACT
            assertThat(topicRepository.saved).hasSize(1);
            Topic topic = topicRepository.saved.get(0);
            assertThat(topic.getId()).isEqualTo(expected.id());
            assertThat(topic.getFolderId()).isEqualTo(saved.getFolderId());
            assertThat(topic.getFileId()).isEqualTo(content.getId());
            assertThat(topic.getSeq()).isEqualTo(1);
            assertThat(topic.getTitle()).isEqualTo("제목");
            assertThat(topic.getSourceText()).isEqualTo("<<<PAGE 1>>>\n청크");
            assertThat(topic.getKnowledgeType()).isEqualTo(KnowledgeType.FACT);
            assertThat(topic.getCreatedAt()).isNotNull();
            // 개념 — 주제 ID 로, 생성기가 정한 ID 그대로
            assertThat(conceptRepository.saved)
                    .extracting(c -> c.getId(), c -> c.getTopicId(), c -> c.getName(), c -> c.getDefinition())
                    .containsExactly(
                            tuple(expected.concepts().get(0).id(), expected.id(), "프로세스", "실행 중인 프로그램"),
                            tuple(expected.concepts().get(1).id(), expected.id(), "스레드", "실행 단위"));
            // 퀴즈 — 주제·개념을 가리키고 근거 문장·쪽수를 가진다(DEV-628)
            List<Quiz> quizzes = folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes();
            assertThat(quizzes).extracting(Quiz::getTopicId).containsOnly(expected.id());
            assertThat(quizzes).extracting(Quiz::getConceptId)
                    .containsExactly(expected.concepts().get(0).id(), expected.concepts().get(1).id());
            assertThat(quizzes).extracting(Quiz::getEvidenceSentence).containsOnly("근거");
            assertThat(quizzes).extracting(Quiz::getEvidencePages).containsOnly(List.of(1));
            // 주제·개념이 폴더(퀴즈)보다 먼저 저장된다
            assertThat(saveOrder).containsExactly("topic", "concept", "folder");
        }

        @Test
        void staged_모드_파일마다_주제가_그_파일_ID로_저장된다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            Content pdf = contentRepository.save(Content.create("file-2", "member-1", "강의.pdf", FileType.PDF, 9L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member-1/deck.pdf"));
            QuizGenerationJob twoFiles = jobRepository.save(QuizGenerationJob.start("member-1", "묶음",
                    List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()),
                            new QuizGenerationJob.JobFile(pdf.getId(), pdf.getName()))));
            when(stagedGenerator.generate(any(), any())).thenAnswer(call -> staged("문항"));

            generationService.generateAsync(twoFiles.getId());

            QuizGenerationJob saved = jobRepository.findById(twoFiles.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(topicRepository.saved).extracting(Topic::getFileId, Topic::getFolderId)
                    .containsExactly(tuple(content.getId(), saved.getFolderId()),
                            tuple(pdf.getId(), saved.getFolderId()));
        }

        @Test
        void 다른_경로는_주제를_저장하지_않는다() {
            router = new GenerationRouter("cluster", true);
            generationService = serviceWith(new RecordingAnalytics());
            when(clusterGenerator.generate(any())).thenReturn(List.of(new QuizCommand("질문", "답",
                    List.of("답", "오답1", "오답2", "오답3"))));

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(topicRepository.saved).isEmpty();
            assertThat(conceptRepository.saved).isEmpty();
            assertThat(saveOrder).containsExactly("folder");
        }

        @Test
        void 주제_저장이_실패하면_폴더를_만들지_않고_잡이_실패한다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            when(stagedGenerator.generate(any(), any())).thenReturn(staged("문항"));
            topicRepository.error = new RuntimeException("db down");

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(folderRepository.count()).isZero();
            assertThat(conceptRepository.saved).isEmpty();
        }

        @Test
        void staged_모드는_단계_생성기로_만들고_출처를_태깅한다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            when(stagedGenerator.generate(any(), any())).thenReturn(staged("단계 문항 1", "단계 문항 2"));

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            List<Quiz> quizzes = folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes();
            assertThat(quizzes).extracting(Quiz::getQuestion).containsExactly("단계 문항 1", "단계 문항 2");
            assertThat(quizzes).extracting(Quiz::getSourceFileId).containsOnly(content.getId());
            verifyNoInteractions(clusterGenerator, pdfGenerator, pdfTranscribeGenerator);
            Timer fileTimer = meterRegistry.find("quiz.generation.file").tag("route", "STAGED").timer();
            assertThat(fileTimer).isNotNull();
        }

        @Test
        void staged_모드_파일_하나_실패는_다른_파일을_막지_않는다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            Content pdf = contentRepository.save(Content.create("file-2", "member-1", "강의.pdf", FileType.PDF, 9L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member-1/deck.pdf"));
            QuizGenerationJob twoFiles = jobRepository.save(QuizGenerationJob.start("member-1", "묶음",
                    List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()),
                            new QuizGenerationJob.JobFile(pdf.getId(), pdf.getName()))));
            when(stagedGenerator.generate(any(), any())).thenAnswer(call -> {
                if (((Content) call.getArgument(0)).getId().equals("file-2")) {
                    throw new ConceptExtractionEmptyException();
                }
                return staged("노트 문항");
            });

            generationService.generateAsync(twoFiles.getId());

            QuizGenerationJob saved = jobRepository.findById(twoFiles.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.failedFileDetails()).extracting(QuizGenerationJob.FailedFile::failureCode)
                    .containsExactly(QuizGenerationFailureCode.CONCEPT_EXTRACTION_EMPTY);
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes())
                    .extracting(Quiz::getQuestion).containsExactly("노트 문항");
        }

        @Test
        void staged_모드_전부_실패하면_사유_코드가_그대로_내려간다() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            when(stagedGenerator.generate(any(), any())).thenThrow(new EmptyQuizSourceException());

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(saved.getFailureCode()).isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
        }

        // 진행률(DEV-655) — 단계 신호로 오른 잡 진행률을 마지막 저장값보다 5%p 이상 오를 때만 전용 경로로 저장한다
        @Test
        void staged_모드는_단계_신호로_오른_잡_진행률을_5퍼센트포인트마다_전용_경로로_저장한다() {
            // given
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            when(stagedGenerator.generate(any(), any())).thenAnswer(call -> {
                StagedProgress progress = call.getArgument(1);
                progress.prepared();      // 파일 45 → 잡 42: 저장
                progress.chunked(10);     // 파일 50 → 잡 47: +5 저장
                progress.stepsDone(1);    // 파일 51 → 잡 48: +1 이라 저장 안 함
                progress.stepsDone(5);    // 파일 60 → 잡 57: +10 저장
                progress.stepsDone(24);   // 파일 100 → 잡 95: 저장
                return staged("문항");
            });

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(progressRepository.raised).containsExactly(42, 47, 57, 95);
            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.getProgress()).isEqualTo(100);
        }

        @Test
        void 진행률_저장이_실패해도_생성은_계속된다() {
            // given
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            progressRepository.fail = true;
            when(stagedGenerator.generate(any(), any())).thenAnswer(call -> {
                StagedProgress progress = call.getArgument(1);
                progress.prepared();
                progress.chunked(1);
                return staged("문항");
            });

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus())
                    .isEqualTo(QuizGenerationStatus.SUCCEEDED);
        }
    }

    // 잡 실행 중 MDC에 jobId를 심어 로그(구조화 필드)와 Sentry 이벤트(태그)가 "어느 잡"인지 알 수 있게 한다.
    // 워크벤치의 WorkbenchTraceContext와 같은 패턴 — 진입 시 put, 끝나면 반드시 remove(풀 스레드 오염 방지).
    @Nested
    class 잡_컨텍스트 {

        @Test
        void 실행_중엔_MDC에_jobId가_있고_끝나면_지워진다() {
            // given
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(llmClient.jobIdSeenInMdc).isEqualTo(job.getId());
            assertThat(MDC.get("jobId")).isNull();
        }

        @Test
        void 잡이_실패해도_MDC의_jobId는_지워진다() {
            // given
            llmClient.error = new RuntimeException("LLM 장애");

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(MDC.get("jobId")).isNull();
        }
    }

    // 리그 v3 — 사용자 리그의 생성 잡: 폴더 용도를 확장점에 묻고, 결과를 알린다
    static class RecordingHook implements QuizGenerationHook {
        QuizFolderPurpose purpose = QuizFolderPurpose.NORMAL;
        final List<String> events = new ArrayList<>();
        RuntimeException failOnNotify;

        @Override
        public QuizFolderPurpose folderPurpose(String jobId) {
            events.add("purpose:" + jobId);
            return purpose;
        }

        @Override
        public void onSucceeded(String jobId, String folderId) {
            events.add("succeeded:" + jobId + ":" + folderId);
            if (failOnNotify != null) {
                throw failOnNotify;
            }
        }

        @Override
        public void onFailed(String jobId) {
            events.add("failed:" + jobId);
        }
    }

    @Nested
    class 잡_결과_확장점 {

        RecordingHook hook;

        @BeforeEach
        void addHook() {
            hook = new RecordingHook();
            hooks.add(hook);
            generationService = serviceWith(new RecordingAnalytics());
        }

        @Test
        void LEAGUE_용도면_리그_문제집으로_만들고_복습_카드와_즉시_푸시를_건너뛴다() {
            // given
            hook.purpose = QuizFolderPurpose.LEAGUE;
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            QuizFolder folder = folderRepository.findById(job.getFolderId()).orElseThrow();
            assertThat(folder.isLeagueFolder()).isTrue();
            assertThat(reviewCardRepository.findByQuizId(folder.getQuizzes().get(0).getId())).isEmpty();
            org.mockito.Mockito.verifyNoInteractions(pushRescheduler);
            assertThat(hook.events).containsExactly("purpose:" + job.getId(),
                    "succeeded:" + job.getId() + ":" + folder.getId());
        }

        @Test
        void NORMAL_용도면_평소처럼_카드를_만들고_성공을_알린다() {
            // given
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then
            QuizFolder folder = folderRepository.findById(job.getFolderId()).orElseThrow();
            assertThat(folder.isLeagueFolder()).isFalse();
            assertThat(reviewCardRepository.findByQuizId(folder.getQuizzes().get(0).getId())).isPresent();
            verify(pushRescheduler).scheduleImmediate("member-1");
            assertThat(hook.events).contains("succeeded:" + job.getId() + ":" + folder.getId());
        }

        @Test
        void 전_파일이_실패하면_정산_뒤에_실패를_알린다() {
            // given
            llmClient.error = new RuntimeException("LLM 장애");

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(hook.events).containsExactly("failed:" + job.getId());
            verify(billingService).settle("member-1", job.getId(), job.totalCredits());
        }

        @Test
        void 폴더_생성_단계에서_실패해도_실패를_알린다() {
            // given
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));
            folderRepository.error = new RuntimeException("DB 장애");

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(hook.events).containsExactly("purpose:" + job.getId(), "failed:" + job.getId());
        }

        @Test
        void 통지가_실패해도_잡은_SUCCEEDED_그대로다() {
            // given
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));
            hook.failOnNotify = new IllegalStateException("리그 저장 실패");

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(jobRepository.findById(job.getId()).orElseThrow().getStatus())
                    .isEqualTo(QuizGenerationStatus.SUCCEEDED);
        }
    }

    @Nested
    class 생성_성공 {

        @Test
        void 파일을_로드해_LLM을_거쳐_폴더를_만들고_잡이_SUCCEEDED가_된다() {
            // given
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(job.getProgress()).isEqualTo(100);
            QuizFolder folder = folderRepository.findById(job.getFolderId()).orElseThrow();
            assertThat(folder.getMemberId()).isEqualTo("member-1");
            assertThat(folder.getSources()).hasSize(1);
            assertThat(folder.getSources().get(0).fileId()).isEqualTo(content.getId());
            assertThat(folder.getName()).isEqualTo("공부 노트");
            assertThat(folder.getQuizzes()).hasSize(1);
            // 피처 1: 생성된 퀴즈마다 복습 카드가 붙는다 (생성 즉시 due)
            String quizId = folder.getQuizzes().get(0).getId();
            assertThat(reviewCardRepository.findByQuizId(quizId)).isPresent();
            assertThat(reviewCardRepository.findByQuizId(quizId).orElseThrow().getDueAt()).isNotNull();
        }

        @Test
        void 파일의_S3_URL과_빈_query로_LLM을_부른다() {
            // given
            llmClient.commands = List.of(mcq("q", "a"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(llmClient.lastSource.documentUrl()).isEqualTo(content.getUrl());
            // 통째 생성도 운영 생성 모델을 넘긴다 — 예전엔 모델 없이 불러 Bedrock 클라이언트 기본 모델로 갔다 (DEV-596)
            assertThat(llmClient.lastModelId).isEqualTo("gen-model");
            assertThat(llmClient.lastQuery).isEmpty();
        }

        @Test
        void 노션_콘텐츠는_이관된_이미지를_순번대로_실어_LLM에_전달한다() {
            // given — 저장 순서와 무관하게 순번 오름차순으로 전달돼야 한다
            Content notionContent = contentRepository.save(Content.createFromNotion(
                    "file-notion", "member-1", "노션 노트", FileType.MD, 42L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/m/notion/page-1.md", "page-1"));
            notionImageRepository.put(notionContent.getId(), List.of(
                    NotionImage.create("img-2", notionContent.getId(), 2, "k/2.png", "https://s3/2.png", ImageType.PNG, 30L, true),
                    NotionImage.create("img-0", notionContent.getId(), 0, "k/0.png", "https://s3/0.png", ImageType.PNG, 10L, false),
                    NotionImage.create("img-1", notionContent.getId(), 1, "k/1.svg", "https://s3/1.svg", ImageType.OTHER, 20L, false)));
            QuizGenerationJob notionJob = jobRepository.save(QuizGenerationJob.start("member-1", "노션 노트",
                    List.of(new QuizGenerationJob.JobFile(notionContent.getId(), notionContent.getName()))));
            llmClient.commands = List.of(mcq("q", "a"));

            // when
            generationService.generateAsync(notionJob.getId());

            // then — OTHER도 목록에는 포함된다(첨부 여부·표식은 어댑터 책임)
            assertThat(llmClient.lastSource.images())
                    .extracting(QuizSourceImage::order).containsExactly(0, 1, 2);
            assertThat(llmClient.lastSource.images())
                    .extracting(QuizSourceImage::url)
                    .containsExactly("https://s3/0.png", "https://s3/1.svg", "https://s3/2.png");
            assertThat(llmClient.lastSource.images())
                    .extracting(QuizSourceImage::type)
                    .containsExactly(ImageType.PNG, ImageType.OTHER, ImageType.PNG);
            assertThat(llmClient.lastSource.images())
                    .extracting(QuizSourceImage::downscaled)
                    .containsExactly(false, false, true);
        }

        @Test
        void 파일_업로드_콘텐츠는_이미지_없이_전달한다() {
            // given — setUp의 content는 파일 업로드 유래(notionPageId 없음)
            llmClient.commands = List.of(mcq("q", "a"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(llmClient.lastSource.images()).isEmpty();
        }

        @Test
        void 파일을_처리할_때마다_progress가_폴더_저장_전_상한_95_안에서_오른다() {
            QuizGenerationJob multiJob = QuizGenerationJob.start("m", "폴더",
                    List.of(new QuizGenerationJob.JobFile("f1", "a"), new QuizGenerationJob.JobFile("f2", "b")));
            multiJob.fileSucceeded("f1");
            assertThat(multiJob.getProgress()).isEqualTo(47);
            multiJob.fileFailed("f2", "err");
            assertThat(multiJob.getProgress()).isEqualTo(95);
            assertThat(multiJob.failedFileNames()).containsExactly("b");
            assertThat(multiJob.hasAnySucceededFile()).isTrue();
            assertThat(multiJob.succeededFileIds()).containsExactly("f1");
        }

        @Test
        void 생성된_퀴즈마다_원본_소스가_태깅되고_복수_파일도_파일별로_귀속된다() {
            // given — 파일 업로드 1개 + 노션 1개를 한 폴더로 묶는 잡
            Content notionContent = contentRepository.save(Content.createFromNotion(
                    "file-notion", "member-1", "노션 노트", FileType.MD, 42L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/m/notion/page-1.md", "page-1"));
            QuizGenerationJob mixedJob = jobRepository.save(QuizGenerationJob.start("member-1", "혼합 폴더",
                    List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()),
                            new QuizGenerationJob.JobFile(notionContent.getId(), notionContent.getName()))));
            llmClient.commands = List.of(mcq("q", "a"));

            // when
            generationService.generateAsync(mixedJob.getId());

            // then — 퀴즈 2개가 각자 제 파일로 귀속된다(커맨드 풀링 전 태깅)
            QuizFolder folder = folderRepository.findById(mixedJob.getFolderId()).orElseThrow();
            assertThat(folder.getQuizzes()).hasSize(2);
            assertThat(folder.getQuizzes())
                    .extracting(q -> q.getSourceFileId(), q -> q.getSourceName(), q -> q.getSourceType())
                    .containsExactlyInAnyOrder(
                            tuple(content.getId(), "공부 노트", SourceType.FILE),
                            tuple(notionContent.getId(), "노션 노트", SourceType.NOTION));
            // 폴더 소스 타입도 실제 유래를 따른다 — 노션 유래를 FILE 로 저장하던 버그 회귀 방지
            assertThat(folder.getSources())
                    .extracting(s -> s.fileId(), s -> s.sourceType())
                    .containsExactlyInAnyOrder(
                            tuple(content.getId(), SourceType.FILE),
                            tuple(notionContent.getId(), SourceType.NOTION));
        }

        @Test
        void 두_파일_중_첫_번째만_LLM이_실패하면_잡이_SUCCEEDED이고_실패_파일명과_성공_파일_소스만_폴더에_담긴다() {
            // given — 파일 2개: 첫 번째는 LLM 실패, 두 번째는 성공
            Content failContent = contentRepository.save(Content.create(
                    "file-fail", "member-1", "실패 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/fail.md"));
            Content okContent = contentRepository.save(Content.create(
                    "file-ok", "member-1", "성공 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/ok.md"));
            QuizGenerationJob multiJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "반쪽 폴더",
                            List.of(
                                    new QuizGenerationJob.JobFile(failContent.getId(), failContent.getName()),
                                    new QuizGenerationJob.JobFile(okContent.getId(), okContent.getName()))));
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));
            llmClient.failOnce = true;  // 첫 번째 LLM 호출만 실패

            // when
            generationService.generateAsync(multiJob.getId());

            // then — 잡은 SUCCEEDED (부분 성공), 실패 파일명 1개
            assertThat(multiJob.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(multiJob.getProgress()).isEqualTo(100);
            assertThat(multiJob.failedFileNames()).containsExactly("실패 노트");

            // 폴더 소스에는 성공한 파일만 포함됨
            QuizFolder folder = folderRepository.findById(multiJob.getFolderId()).orElseThrow();
            assertThat(folder.getSources()).hasSize(1);
            assertThat(folder.getSources().get(0).fileId()).isEqualTo(okContent.getId());
        }
    }

    @Nested
    class 병렬_처리 {

        static final long WAIT_SECONDS = 5;

        Content fileA;
        Content fileB;
        QuizGenerationJob twoFileJob;

        @BeforeEach
        void twoFiles() {
            fileA = contentRepository.save(Content.create(
                    "file-a", "member-1", "A 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/a.md"));
            fileB = contentRepository.save(Content.create(
                    "file-b", "member-1", "B 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/b.md"));
            twoFileJob = jobRepository.save(QuizGenerationJob.start("member-1", "두 파일 폴더", List.of(
                    new QuizGenerationJob.JobFile(fileA.getId(), fileA.getName()),
                    new QuizGenerationJob.JobFile(fileB.getId(), fileB.getName()))));
        }

        // 두 호출이 모두 들어올 때까지 각 호출을 잡아 둔다 — 순차 구현이면 첫 호출이 시간 초과로 실패한다
        @Test
        void 한_잡의_파일들은_동시에_LLM을_탄다() {
            CountDownLatch bothEntered = new CountDownLatch(2);
            LlmClient gate = new GatedLlmClient(source -> {
                bothEntered.countDown();
                if (!bothEntered.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("두 파일이 동시에 LLM 을 타지 않았다");
                }
                return List.of(mcq(source.documentUrl(), "정답"));
            });
            QuizGenerationService parallel = serviceWith(gate, virtualThreads(), new LlmConcurrencyLimiter(8));

            parallel.generateAsync(twoFileJob.getId());

            assertThat(twoFileJob.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(twoFileJob.failedFileNames()).isEmpty();
        }

        // B 가 먼저 끝나도 폴더 문항은 파일 순서(A → B)를 유지한다
        @Test
        void 뒤_파일이_먼저_끝나도_문항은_파일_순서대로_폴더에_담긴다() {
            CountDownLatch bDone = new CountDownLatch(1);
            LlmClient gate = new GatedLlmClient(source -> {
                if (source.documentUrl().endsWith("/a.md")) {
                    if (!bDone.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("B 가 끝나기를 기다리다 시간 초과");
                    }
                    return List.of(mcq("A 질문", "A 정답"));
                }
                List<QuizCommand> b = List.of(mcq("B 질문", "B 정답"));
                bDone.countDown();
                return b;
            });
            QuizGenerationService parallel = serviceWith(gate, virtualThreads(), new LlmConcurrencyLimiter(8));

            parallel.generateAsync(twoFileJob.getId());

            QuizFolder folder = folderRepository.findById(twoFileJob.getFolderId()).orElseThrow();
            assertThat(folder.getQuizzes()).extracting(Quiz::getQuestion, Quiz::getSourceFileId)
                    .containsExactly(tuple("A 질문", fileA.getId()), tuple("B 질문", fileB.getId()));
        }

        // A 가 끝나고 B 가 아직 도는 중에 잡을 조회하면 progress 47(95 × 1/2) 이 이미 저장되어 있어야 한다
        @Test
        void 먼저_끝난_파일은_나머지가_도는_중에도_잡_progress에_반영된다() throws Exception {
            CountDownLatch bEntered = new CountDownLatch(1);
            CountDownLatch releaseB = new CountDownLatch(1);
            LlmClient gate = new GatedLlmClient(source -> {
                if (source.documentUrl().endsWith("/b.md")) {
                    bEntered.countDown();
                    if (!releaseB.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("B 해제를 기다리다 시간 초과");
                    }
                }
                return List.of(mcq(source.documentUrl(), "정답"));
            });
            QuizGenerationService parallel = serviceWith(gate, virtualThreads(), new LlmConcurrencyLimiter(8));

            Thread jobThread = new Thread(() -> parallel.generateAsync(twoFileJob.getId()));
            jobThread.start();
            try {
                assertThat(bEntered.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("B 가 LLM 에 진입").isTrue();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
                while (jobRepository.findById(twoFileJob.getId()).orElseThrow().getProgress() < 47
                        && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertThat(jobRepository.findById(twoFileJob.getId()).orElseThrow().getProgress()).isEqualTo(47);
                assertThat(twoFileJob.getStatus()).isEqualTo(QuizGenerationStatus.RUNNING);
            } finally {
                releaseB.countDown();
                jobThread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            }
            assertThat(twoFileJob.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(twoFileJob.getProgress()).isEqualTo(100);
        }

        @Test
        void 병렬에서도_한_파일_실패는_부분_성공으로_남고_성공_파일만_폴더에_담긴다() {
            LlmClient gate = new GatedLlmClient(source -> {
                if (source.documentUrl().endsWith("/a.md")) {
                    throw new EmptyQuizSourceException();
                }
                return List.of(mcq("B 질문", "B 정답"));
            });
            QuizGenerationService parallel = serviceWith(gate, virtualThreads(), new LlmConcurrencyLimiter(8));

            parallel.generateAsync(twoFileJob.getId());

            assertThat(twoFileJob.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(twoFileJob.failedFileNames()).containsExactly("A 노트");
            assertThat(twoFileJob.failedFileDetails()).extracting(QuizGenerationJob.FailedFile::failureCode)
                    .containsExactly(QuizGenerationFailureCode.EMPTY_CONTENT);
            QuizFolder folder = folderRepository.findById(twoFileJob.getFolderId()).orElseThrow();
            assertThat(folder.getSources()).extracting(fileSource -> fileSource.fileId())
                    .containsExactly(fileB.getId());
        }

        // 통째(WHOLE_FILE) 호출도 다른 경로처럼 Bedrock 세마포어를 거쳐야 한다 — 퍼밋 1 이면 두 파일이 겹쳐 나가지 못한다
        @Test
        void 통째_파일_호출은_Bedrock_동시성_상한을_거친다() {
            AtomicInteger inFlight = new AtomicInteger();
            AtomicInteger maxInFlight = new AtomicInteger();
            LlmClient gate = new GatedLlmClient(source -> {
                int now = inFlight.incrementAndGet();
                maxInFlight.accumulateAndGet(now, Math::max);
                try {
                    Thread.sleep(100);
                } finally {
                    inFlight.decrementAndGet();
                }
                return List.of(mcq(source.documentUrl(), "정답"));
            });
            QuizGenerationService parallel = serviceWith(gate, virtualThreads(), new LlmConcurrencyLimiter(1));

            parallel.generateAsync(twoFileJob.getId());

            assertThat(twoFileJob.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(maxInFlight.get()).as("동시에 나간 LLM 호출 수").isEqualTo(1);
        }

        QuizGenerationService serviceWith(LlmClient client, TaskExecutor executor, LlmConcurrencyLimiter limiter) {
            return QuizGenerationServiceTest.this.serviceWith(client, executor, limiter,
                    new RecordingAnalytics(), titleGenerator(client, false));
        }
    }

    @Nested
    class LLM_트레이스 {

        Content fileA;
        Content fileB;
        QuizGenerationJob twoFileJob;

        @BeforeEach
        void twoFiles() {
            fileA = contentRepository.save(Content.create(
                    "file-a", "member-1", "A 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/a.md"));
            fileB = contentRepository.save(Content.create(
                    "file-b", "member-1", "B 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/b.md"));
            twoFileJob = jobRepository.save(QuizGenerationJob.start("member-1", "두 파일 폴더", List.of(
                    new QuizGenerationJob.JobFile(fileA.getId(), fileA.getName()),
                    new QuizGenerationJob.JobFile(fileB.getId(), fileB.getName()))));
        }

        // LLM 클라이언트처럼 호출마다 스팬을 하나 연다 — 스팬 이름에 문서 URL을 실어 어느 파일의 호출인지 구분한다
        LlmClient spanningClient() {
            return new GatedLlmClient(source -> {
                spanTracer.spanBuilder("chat " + source.documentUrl()).startSpan().end();
                return List.of(mcq(source.documentUrl(), "정답"));
            });
        }

        List<SpanData> fileSpans() {
            return spanExporter.getFinishedSpanItems().stream()
                    .filter(s -> s.getName().equals(LlmFileTrace.SPAN_NAME))
                    .toList();
        }

        SpanData fileSpanOf(Content file) {
            return fileSpans().stream()
                    .filter(s -> file.getId().equals(attr(s, "langfuse.trace.metadata.file_id")))
                    .findFirst()
                    .orElseThrow();
        }

        SpanData chatSpanOf(Content file) {
            return spanExporter.getFinishedSpanItems().stream()
                    .filter(s -> s.getName().equals("chat " + file.getUrl()))
                    .findFirst()
                    .orElseThrow();
        }

        static String attr(SpanData span, String key) {
            return span.getAttributes().get(AttributeKey.stringKey(key));
        }

        @Test
        void 파일마다_LLM_호출이_그_파일의_트레이스_하나로_묶인다() {
            // given
            QuizGenerationService service = serviceWith(spanningClient(), virtualThreads(),
                    new LlmConcurrencyLimiter(8));

            // when
            service.generateAsync(twoFileJob.getId());

            // then
            assertThat(fileSpans()).hasSize(2);
            for (Content file : List.of(fileA, fileB)) {
                SpanData fileSpan = fileSpanOf(file);
                SpanData chat = chatSpanOf(file);
                assertThat(chat.getTraceId()).isEqualTo(fileSpan.getTraceId());
                assertThat(chat.getParentSpanId()).isEqualTo(fileSpan.getSpanId());
            }
            assertThat(fileSpanOf(fileA).getTraceId()).isNotEqualTo(fileSpanOf(fileB).getTraceId());
        }

        @Test
        void 파일_트레이스에_잡은_세션_회원은_사용자_경로는_트레이스_이름으로_남는다() {
            // given
            QuizGenerationService service = serviceWith(spanningClient(), new SyncTaskExecutor(),
                    new LlmConcurrencyLimiter(8));

            // when
            service.generateAsync(twoFileJob.getId());

            // then
            SpanData fileSpan = fileSpanOf(fileA);
            assertThat(attr(fileSpan, "langfuse.session.id")).isEqualTo(twoFileJob.getId());
            assertThat(attr(fileSpan, "langfuse.user.id")).isEqualTo("member-1");
            assertThat(attr(fileSpan, "langfuse.trace.name")).isEqualTo("quiz-generation/WHOLE_FILE");
            assertThat(attr(fileSpan, "langfuse.trace.metadata.file_type")).isEqualTo("MD");
        }

        @Test
        void 실패한_파일의_트레이스는_ERROR와_실패_코드를_남기고_성공한_파일은_남기지_않는다() {
            // given
            LlmClient failingB = new GatedLlmClient(source -> {
                if (source.documentUrl().equals(fileB.getUrl())) {
                    throw new EmptyQuizSourceException();
                }
                return List.of(mcq(source.documentUrl(), "정답"));
            });
            QuizGenerationService service = serviceWith(failingB, new SyncTaskExecutor(),
                    new LlmConcurrencyLimiter(8));

            // when
            service.generateAsync(twoFileJob.getId());

            // then
            SpanData failed = fileSpanOf(fileB);
            assertThat(failed.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(attr(failed, "langfuse.trace.metadata.failure_code"))
                    .isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT.name());
            SpanData succeeded = fileSpanOf(fileA);
            assertThat(succeeded.getStatus().getStatusCode()).isNotEqualTo(StatusCode.ERROR);
            assertThat(attr(succeeded, "langfuse.trace.metadata.failure_code")).isNull();
        }

        static Long llmInputTokensOf(SpanData span) {
            return span.getAttributes().get(AttributeKey.longKey("langfuse.trace.metadata.llm_input_tokens"));
        }

        @Test
        void 파일에_저장된_LLM_입력_토큰_수를_그_파일의_트레이스에_남기고_없으면_생략한다() {
            // given — 생성 요청 때 측정된 값(A만 있음)
            contentRepository.updateLlmInputTokens(fileA.getId(), 13_000);
            QuizGenerationService service = serviceWith(spanningClient(), new SyncTaskExecutor(),
                    new LlmConcurrencyLimiter(8));

            // when
            service.generateAsync(twoFileJob.getId());

            // then
            assertThat(llmInputTokensOf(fileSpanOf(fileA))).isEqualTo(13_000L);
            assertThat(llmInputTokensOf(fileSpanOf(fileB))).isNull();
        }

        @Test
        void 라우팅이_실패해도_LLM_입력_토큰_수는_트레이스에_남는다() {
            // given
            contentRepository.updateLlmInputTokens(fileA.getId(), 13_000);
            router = mock(GenerationRouter.class);
            when(router.route(any())).thenThrow(new IllegalStateException("라우팅 실패"));
            QuizGenerationService service = serviceWith(spanningClient(), new SyncTaskExecutor(),
                    new LlmConcurrencyLimiter(8));

            // when
            service.generateAsync(twoFileJob.getId());

            // then
            SpanData fileSpan = fileSpanOf(fileA);
            assertThat(fileSpan.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(llmInputTokensOf(fileSpan)).isEqualTo(13_000L);
        }

        QuizGenerationService serviceWith(LlmClient client, TaskExecutor executor, LlmConcurrencyLimiter limiter) {
            return QuizGenerationServiceTest.this.serviceWith(client, executor, limiter,
                    new RecordingAnalytics(), titleGenerator(client, false));
        }
    }

    @Nested
    class 폴더_제목_자동_생성 {

        QuizGenerationJob imageJob;

        @BeforeEach
        void enableTitleGeneration() {
            generationService = serviceWith(llmClient, new SyncTaskExecutor(), new LlmConcurrencyLimiter(8),
                    new RecordingAnalytics(), titleGenerator(llmClient, true));
            llmClient.commands = List.of(mcq("라운드 로빈이란?", "답"));
            // AI 제목 적용 대상 — 자동 명명 + 이미지 소스(2026-10-01 이미지 한정 결정).
            imageJob = jobRepository.save(QuizGenerationJob.start(
                    "member-1", "09/28 사진 문제집",
                    List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName())),
                    GenerationSource.IMAGE));
        }

        @Test
        void 자동_명명_이미지_잡은_완료_시_AI_제목으로_폴더를_만들고_잡_폴더명도_갱신한다() {
            llmClient.folderTitle = "운영체제 스케줄링";

            generationService.generateAsync(imageJob.getId());

            QuizGenerationJob saved = jobRepository.findById(imageJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.getFolderName()).isEqualTo("운영체제 스케줄링");
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getName())
                    .isEqualTo("운영체제 스케줄링");
            assertThat(llmClient.lastFolderTitleUserPrompt).contains("라운드 로빈이란?");
            // 폴더 제목도 라우터 경유로 폴더 제목 모델을 넘긴다 (DEV-596)
            assertThat(llmClient.lastFolderTitleModelId).isEqualTo("title-model");
        }

        @Test
        void 파일_소스는_자동_명명이어도_제목을_생성하지_않는다() {
            // 이미지 한정(2026-10-01) — 파일·노션 유래 이름(파일명·페이지 제목)은 그대로 둔다. 전 소스 확대는 후속.
            llmClient.folderTitle = "운영체제 스케줄링";

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.getFolderName()).isEqualTo("공부 노트");
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getName())
                    .isEqualTo("공부 노트");
            assertThat(llmClient.lastFolderTitleUserPrompt).isNull();
        }

        @Test
        void 사용자가_이름을_지정한_이미지_잡은_제목을_생성하지_않는다() {
            QuizGenerationJob named = jobRepository.save(QuizGenerationJob.start(
                    "member-1", "내 폴더",
                    List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName())),
                    GenerationSource.IMAGE, FolderNameOrigin.USER));
            llmClient.folderTitle = "운영체제 스케줄링";

            generationService.generateAsync(named.getId());

            QuizGenerationJob saved = jobRepository.findById(named.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.getFolderName()).isEqualTo("내 폴더");
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getName())
                    .isEqualTo("내 폴더");
            assertThat(llmClient.lastFolderTitleUserPrompt).isNull();
        }

        @Test
        void 제목_생성이_실패해도_잡은_성공하고_기존_이름을_쓴다() {
            llmClient.folderTitle = null; // 제목 호출이 예외를 던진다

            generationService.generateAsync(imageJob.getId());

            QuizGenerationJob saved = jobRepository.findById(imageJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.getFolderName()).isEqualTo("09/28 사진 문제집");
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getName())
                    .isEqualTo("09/28 사진 문제집");
        }
    }

    @Nested
    class 생성_실패 {

        @Test
        void 존재하지_않는_파일을_참조하는_잡은_FAILED가_된다() {
            // given
            QuizGenerationJob orphan = jobRepository.save(
                    QuizGenerationJob.start("member-1", "고아 폴더",
                            List.of(new QuizGenerationJob.JobFile("unknown-file", "unknown"))));

            // when
            generationService.generateAsync(orphan.getId());

            // then
            assertThat(orphan.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
        }

        @Test
        void 유효한_퀴즈가_하나도_없으면_잡만_FAILED가_되고_폴더는_만들어지지_않는다() {
            // given
            llmClient.commands = List.of(new QuizCommand("", ""));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getErrorMessage()).isNotBlank();
            assertThat(folderRepository.count()).isZero();
        }

        @Test
        void 객관식_보기가_누락되면_잡이_FAILED가_되고_폴더는_만들어지지_않는다() {
            // given - 문제/정답은 있으나 보기가 없는 응답
            llmClient.commands = List.of(new QuizCommand("질문", "정답"));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getErrorMessage()).isNotBlank();
            assertThat(folderRepository.count()).isZero();
        }

        @Test
        void 정답이_보기에_없으면_잡이_FAILED가_된다() {
            // given - 보기 4개지만 정답(answer)이 보기 중에 없음
            llmClient.commands = List.of(new QuizCommand("질문", "정답",
                    List.of("오답1", "오답2", "오답3", "오답4")));

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(folderRepository.count()).isZero();
        }

        @Test
        void LLM이_빈_소스_예외를_던지면_파일_실패_사유로_기록된다() {
            // given
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.failedFileDetails())
                    .containsExactly(new QuizGenerationJob.FailedFile(
                            "공부 노트", QuizGenerationFailureCode.EMPTY_CONTENT,
                            "원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다."));
            assertThat(job.getFailureCode()).isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
        }

        @Test
        void 전_파일이_같은_사유로_실패하면_그_사유가_잡의_errorMessage로_전파된다() {
            // given
            Content second = contentRepository.save(Content.create(
                    "file-2", "member-1", "두번째 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/second.md"));
            QuizGenerationJob multiJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "빈 폴더",
                            List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()),
                                    new QuizGenerationJob.JobFile(second.getId(), second.getName()))));
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(multiJob.getId());

            // then
            assertThat(multiJob.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(multiJob.getErrorMessage()).isEqualTo("원본 자료에 콘텐츠가 없어 문제를 생성할 수 없습니다.");
            assertThat(multiJob.getFailureCode()).isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
        }

        @Test
        void 전_파일이_서로_다른_사유로_실패하면_일반_실패_메시지를_유지한다() {
            // given — 첫 파일은 빈 소스 예외, 두 번째 파일은 존재하지 않는 콘텐츠
            QuizGenerationJob multiJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "빈 폴더",
                            List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()),
                                    new QuizGenerationJob.JobFile("unknown-file", "유령 노트"))));
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(multiJob.getId());

            // then
            assertThat(multiJob.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(multiJob.getErrorMessage()).isEqualTo("모든 파일에서 퀴즈 생성에 실패했습니다.");
        }

        @Test
        void 실패한_잡은_다른_잡에_영향을_주지_않는다() {
            // given
            Content other = contentRepository.save(Content.create(
                    "file-2", "member-1", "두번째", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/other.md"));
            QuizGenerationJob failing = jobRepository.save(
                    QuizGenerationJob.start("member-1", "두번째 폴더",
                            List.of(new QuizGenerationJob.JobFile(other.getId(), other.getName()))));
            llmClient.commands = List.of(mcq("q", "a"));
            llmClient.failOnce = true;

            // when
            generationService.generateAsync(failing.getId());
            generationService.generateAsync(job.getId());

            // then
            assertThat(failing.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
        }
    }

    // 2026-10 개편 — 정산 환불은 파일 수가 아니라 잡 파일에 스냅샷된 크레딧으로 계산한다.
    @Nested
    class 크레딧_정산 {

        Content fail;
        Content ok;
        QuizGenerationJob chargedJob;

        @BeforeEach
        void chargedTwoFileJob() {
            // 토큰 비례 차감 스냅샷 — 첫 파일 3크레딧, 두 번째 파일 2크레딧(총 5 선차감 가정)
            fail = contentRepository.save(Content.create(
                    "file-fail", "member-1", "실패 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/fail.md"));
            ok = contentRepository.save(Content.create(
                    "file-ok", "member-1", "성공 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/ok.md"));
            chargedJob = jobRepository.save(QuizGenerationJob.start("member-1", "정산 폴더",
                    List.of(new QuizGenerationJob.JobFile(fail.getId(), fail.getName(), 3),
                            new QuizGenerationJob.JobFile(ok.getId(), ok.getName(), 2))));
        }

        @Test
        void 부분_실패_잡은_실패_파일의_크레딧_스냅샷만_환불한다() {
            llmClient.commands = List.of(mcq("q", "a"));
            llmClient.failOnce = true; // 첫 파일(3크레딧)만 실패

            generationService.generateAsync(chargedJob.getId());

            assertThat(chargedJob.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            verify(billingService).settle("member-1", chargedJob.getId(), 3);
        }

        @Test
        void 전_파일_성공이면_환불_0으로_정산한다() {
            llmClient.commands = List.of(mcq("q", "a"));

            generationService.generateAsync(chargedJob.getId());

            verify(billingService).settle("member-1", chargedJob.getId(), 0);
        }

        @Test
        void 전_파일_실패_잡은_선차감_전량을_환불한다() {
            llmClient.error = new EmptyQuizSourceException();

            generationService.generateAsync(chargedJob.getId());

            assertThat(chargedJob.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            verify(billingService).settle("member-1", chargedJob.getId(), 5);
        }
    }

    // 메모리 부족 등 Error(DEV-623) — Exception 만 잡던 경계를 지나쳐 잡이 RUNNING·미환불로 남던 문제.
    // 잡은 FAILED(또는 부분 성공)로 정리하고 정산한 뒤 Error 를 다시 던져 JVM 미처리 예외 경로는 유지한다
    @Nested
    class 치명적_오류 {

        Content broken;
        Content ok;
        QuizGenerationJob chargedJob;

        @BeforeEach
        void stagedTwoFileJob() {
            router = new GenerationRouter("staged", true);
            generationService = serviceWith(new RecordingAnalytics());
            broken = contentRepository.save(Content.create(
                    "file-oom", "member-1", "큰 스캔.pdf", FileType.PDF, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member-1/scan.pdf"));
            ok = contentRepository.save(Content.create(
                    "file-ok", "member-1", "노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/member-1/ok.md"));
            chargedJob = jobRepository.save(QuizGenerationJob.start("member-1", "OOM 폴더",
                    List.of(new QuizGenerationJob.JobFile(broken.getId(), broken.getName(), 3),
                            new QuizGenerationJob.JobFile(ok.getId(), ok.getName(), 2))));
        }

        private StagedGeneration oneQuiz(String question) {
            return new StagedGeneration(List.of(StagedGeneration.Topic.of(1, "제목", "목표", "<<<PAGE 1>>>\n청크",
                    List.of(new Concept(1, "프로세스", "실행 중인 프로그램")),
                    List.of(new GeneratedQuiz(question, "답", List.of("답", "오답1", "오답2", "오답3"), 1,
                            false, "근거", List.of(1), true)))));
        }

        @Test
        void 파일_하나가_메모리_부족이면_그_파일만_실패_환불하고_다른_파일_문항은_살린_뒤_다시_던진다() {
            OutOfMemoryError oom = new OutOfMemoryError("Java heap space");
            when(stagedGenerator.generate(any(), any())).thenAnswer(call -> {
                if (((Content) call.getArgument(0)).getId().equals("file-oom")) {
                    throw oom;
                }
                return oneQuiz("노트 문항");
            });

            assertThatThrownBy(() -> generationService.generateAsync(chargedJob.getId())).isSameAs(oom);

            QuizGenerationJob saved = jobRepository.findById(chargedJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.SUCCEEDED);
            assertThat(saved.failedFileDetails())
                    .extracting(QuizGenerationJob.FailedFile::fileName, QuizGenerationJob.FailedFile::failureCode)
                    .containsExactly(tuple("큰 스캔.pdf", QuizGenerationFailureCode.UNKNOWN));
            assertThat(saved.failedFileDetails().get(0).errorMessage()).doesNotContain("Java heap space");
            assertThat(folderRepository.findById(saved.getFolderId()).orElseThrow().getQuizzes())
                    .extracting(Quiz::getQuestion).containsExactly("노트 문항");
            verify(billingService).settle("member-1", chargedJob.getId(), 3);
        }

        @Test
        void 모든_파일이_메모리_부족이면_잡은_FAILED이고_전액_환불한_뒤_다시_던진다() {
            when(stagedGenerator.generate(any(), any())).thenThrow(new OutOfMemoryError("Java heap space"));

            assertThatThrownBy(() -> generationService.generateAsync(chargedJob.getId()))
                    .isInstanceOf(OutOfMemoryError.class);

            QuizGenerationJob saved = jobRepository.findById(chargedJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(saved.getFailureCode()).isEqualTo(QuizGenerationFailureCode.UNKNOWN);
            verify(billingService).settle("member-1", chargedJob.getId(), 5);
        }

        @Test
        void 폴더_생성_단계에서_메모리_부족이면_잡은_FAILED이고_전액_환불한_뒤_다시_던진다() {
            when(stagedGenerator.generate(any(), any())).thenReturn(oneQuiz("문항"));
            folderRepository.fatal = new OutOfMemoryError("Java heap space");

            assertThatThrownBy(() -> generationService.generateAsync(chargedJob.getId()))
                    .isInstanceOf(OutOfMemoryError.class);

            QuizGenerationJob saved = jobRepository.findById(chargedJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(saved.getErrorMessage()).doesNotContain("Java heap space");
            verify(billingService).settle("member-1", chargedJob.getId(), 5);
        }

        @Test
        void 파일_경계_밖에서_터져도_RUNNING으로_남기지_않고_FAILED_전액_환불을_한_번만_한다() {
            when(stagedGenerator.generate(any(), any())).thenReturn(oneQuiz("문항"));
            // 1번째 save = RUNNING 전이, 2번째 = 첫 파일 결과 반영 — 여기서 터지면 파일 경계 밖이다
            jobRepository.saveError = new OutOfMemoryError("Java heap space");
            jobRepository.saveErrorAt = 2;

            assertThatThrownBy(() -> generationService.generateAsync(chargedJob.getId()))
                    .isInstanceOf(OutOfMemoryError.class);

            QuizGenerationJob saved = jobRepository.findById(chargedJob.getId()).orElseThrow();
            assertThat(saved.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            verify(billingService).settle("member-1", chargedJob.getId(), 5);
            org.mockito.Mockito.verifyNoMoreInteractions(billingService);
        }
    }

    @Nested
    class 완료_사건_발행 {

        @Test
        void 성공하면_GENERATE_사건을_정확히_한_번_발행한다() {
            llmClient.commands = List.of(mcq("q", "a"));

            generationService.generateAsync(job.getId());

            QuizGenerationJob saved = jobRepository.findById(job.getId()).orElseThrow();
            assertThat(publishedEvents).containsExactly(new QuizGenerationSucceededEvent(
                    saved.getId(), "member-1", saved.getFolderId(), saved.getFolderName(), QuizGenerationMode.GENERATE));
        }

        @Test
        void 전_파일이_실패하면_발행하지_않는다() {
            llmClient.error = new EmptyQuizSourceException();

            generationService.generateAsync(job.getId());

            assertThat(publishedEvents).isEmpty();
        }

        @Test
        void 폴더_저장이_실패하면_발행하지_않는다() {
            llmClient.commands = List.of(mcq("q", "a"));
            folderRepository.error = new RuntimeException("폴더 저장 실패");

            generationService.generateAsync(job.getId());

            assertThat(job.getStatus()).isEqualTo(QuizGenerationStatus.FAILED);
            assertThat(publishedEvents).isEmpty();
        }

        @Test
        void 발행이_던져도_정산은_수행한다() {
            llmClient.commands = List.of(mcq("q", "a"));
            generationService = serviceWith(llmClient, new SyncTaskExecutor(), new LlmConcurrencyLimiter(8),
                    new RecordingAnalytics(), titleGenerator(llmClient, false), event -> {
                        throw new IllegalStateException("publish down");
                    });

            generationService.generateAsync(job.getId());

            verify(billingService).settle(eq("member-1"), eq(job.getId()), anyInt());
        }
    }

    @Nested
    class 애널리틱스_이벤트 {

        @Test
        void 파일_소스_성공_시_quiz_generation_completed_이벤트와_source_type_file_발신() {
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            content = contentRepository.save(Content.create(
                    "file-evt", "member-1", "파일 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/file/member-1/note.md"));
            QuizGenerationJob fileJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "파일 노트",
                            List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()))));
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));

            generationService.generateAsync(fileJob.getId());

            assertThat(analytics.events).containsExactly("quiz_generation_completed");
            assertThat(analytics.lastSourceType).isEqualTo("file");
            assertThat(analytics.lastQuizCount).isGreaterThan(0);
        }

        @Test
        void 노션_소스_성공_시_source_type이_notion() {
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            Content notionContent = contentRepository.save(Content.createFromNotion(
                    "file-notion", "member-1", "노션 노트", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/notion/member-1/note.md",
                    "notion-page-123"));
            QuizGenerationJob notionJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "노션 노트",
                            List.of(new QuizGenerationJob.JobFile(notionContent.getId(), notionContent.getName()))));
            llmClient.commands = List.of(mcq("개념이란?", "추상화"));

            generationService.generateAsync(notionJob.getId());

            assertThat(analytics.events).containsExactly("quiz_generation_completed");
            assertThat(analytics.lastSourceType).isEqualTo("notion");
        }

        @Test
        void 이미지_출처_잡_성공_시_source_type이_image() {
            // 촬영·앨범 이미지는 클라에서 스캔 PDF로 올라오므로 서버는 파일과 못 가른다 —
            // 잡에 실린 클라이언트 선언 출처(IMAGE)로 계측한다(DEV-571).
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            content = contentRepository.save(Content.create(
                    "file-image-evt", "member-1", "필기 사진", FileType.MD, 10L,
                    "https://test-bucket.s3.us-east-1.amazonaws.com/file/member-1/scan.md"));
            QuizGenerationJob imageJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "필기 사진",
                            List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName())),
                            GenerationSource.IMAGE));
            llmClient.commands = List.of(mcq("광합성이란?", "빛으로 양분 합성"));

            generationService.generateAsync(imageJob.getId());

            assertThat(analytics.events).containsExactly("quiz_generation_completed");
            assertThat(analytics.lastSourceType).isEqualTo("image");
        }

        @Test
        void 전_파일_실패_시_reason은_잡_failureCode_소문자다() {
            // given — 파일 1개가 빈 소스로 실패 → 잡 failureCode EMPTY_CONTENT
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(job.getId());

            // then — API 응답 failureCode와 같은 사실을 같은 값으로 말한다
            assertThat(job.getFailureCode()).isEqualTo(QuizGenerationFailureCode.EMPTY_CONTENT);
            assertThat(analytics.events).containsExactly("quiz_generation_failed");
            assertThat(analytics.lastReason).isEqualTo("empty_content");
        }

        @Test
        void 잡_실패_시_실패_카운터가_stage_job_reason과_함께_증가한다() {
            // given
            generationService = serviceWith(new RecordingAnalytics());
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(job.getId());

            // then — PostHog reason과 같은 값이 메트릭 태그로도 남아 Grafana 알림·집계에 쓰인다
            assertThat(meterRegistry.counter("quiz.generation.failed",
                    "stage", "job", "reason", "empty_content").count()).isEqualTo(1.0);
        }

        @Test
        void 폴더_생성_단계_실패도_실패_카운터에_남는다() {
            // given
            generationService = serviceWith(new RecordingAnalytics());
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));
            folderRepository.error = new RuntimeException("폴더 저장 실패");

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(meterRegistry.counter("quiz.generation.failed",
                    "stage", "job", "reason", "unknown").count()).isEqualTo(1.0);
        }

        @Test
        void 전_파일이_서로_다른_사유로_실패하면_reason은_unknown이다() {
            // given — 첫 파일은 빈 소스(EMPTY_CONTENT), 두 번째는 존재하지 않는 콘텐츠(SOURCE_UNAVAILABLE)
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            QuizGenerationJob multiJob = jobRepository.save(
                    QuizGenerationJob.start("member-1", "빈 폴더",
                            List.of(new QuizGenerationJob.JobFile(content.getId(), content.getName()),
                                    new QuizGenerationJob.JobFile("unknown-file", "유령 노트"))));
            llmClient.error = new EmptyQuizSourceException();

            // when
            generationService.generateAsync(multiJob.getId());

            // then — 마지막 예외가 아니라 잡 레벨 합산값(UNKNOWN)이 그대로 흐른다
            assertThat(multiJob.getFailureCode()).isEqualTo(QuizGenerationFailureCode.UNKNOWN);
            assertThat(analytics.events).containsExactly("quiz_generation_failed");
            assertThat(analytics.lastReason).isEqualTo("unknown");
        }

        @Test
        void 유효하지_않은_보기_시_quiz_generation_failed_invalid_choices_발신() {
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            llmClient.commands = List.of(new QuizCommand("질문", "정답"));

            generationService.generateAsync(job.getId());

            assertThat(analytics.events).containsExactly("quiz_generation_failed");
            assertThat(analytics.lastReason).isEqualTo("invalid_choices");
        }

        @Test
        void 폴더_생성_단계의_기타_예외는_unknown_사유로_발신() {
            // given
            RecordingAnalytics analytics = new RecordingAnalytics();
            generationService = serviceWith(analytics);
            llmClient.commands = List.of(mcq("DDD란?", "도메인 주도 설계"));
            folderRepository.error = new RuntimeException("폴더 저장 실패");

            // when
            generationService.generateAsync(job.getId());

            // then
            assertThat(analytics.events).containsExactly("quiz_generation_failed");
            assertThat(analytics.lastReason).isEqualTo("unknown");
        }
    }

    static final class RecordingAnalytics extends PostHogAnalytics {
        final List<String> events = new ArrayList<>();
        String lastReason;
        Integer lastQuizCount;
        String lastSourceType;

        RecordingAnalytics() {
            super(java.util.Optional.empty(), new PostHogProperties(null, "h", "test"));
        }

        @Override
        public void quizGenerationCompleted(String m, int c, double d, String s) {
            events.add("quiz_generation_completed");
            lastQuizCount = c;
            lastSourceType = s;
        }

        @Override
        public void quizGenerationFailed(String m, String reason) {
            events.add("quiz_generation_failed");
            lastReason = reason;
        }

        @Override
        public void notionImportCompleted(String m) {
            events.add("notion_import_completed");
        }

        @Override
        public void notionImportFailed(String m, String reason) {
            events.add("notion_import_failed");
        }
    }

    // 진행률 전용 저장 기록(DEV-655) — fail 이면 DB 장애처럼 던진다
    static class RecordingProgressRepository implements QuizGenerationJobProgressRepository {

        final List<Integer> raised = new CopyOnWriteArrayList<>();
        volatile boolean fail;

        @Override
        public void raiseProgress(String jobId, int progress) {
            if (fail) {
                throw new IllegalStateException("db down");
            }
            raised.add(progress);
        }
    }

    static class InMemoryJobRepository implements QuizGenerationJobRepository {

        private final Map<String, QuizGenerationJob> store = new ConcurrentHashMap<>();
        final List<Integer> progressHistory = new CopyOnWriteArrayList<>();
        // 지정하면 saveErrorAt 번째 save 에서 한 번만 이 Error 를 던진다 — 파일 경계 밖 치명 오류 재현용(DEV-623)
        Error saveError;
        int saveErrorAt;
        private final AtomicInteger saveCount = new AtomicInteger();

        @Override
        public QuizGenerationJob save(QuizGenerationJob job) {
            if (saveError != null && saveCount.incrementAndGet() == saveErrorAt) {
                throw saveError;
            }
            store.put(job.getId(), job);
            progressHistory.add(job.getProgress());
            return job;
        }

        @Override
        public void deleteById(String jobId) {
            store.remove(jobId);
        }

        @Override
        public Optional<QuizGenerationJob> findById(String jobId) {
            return Optional.ofNullable(store.get(jobId));
        }

        @Override
        public int countFilesStartedSince(String memberId, java.time.Instant since) {
            return store.values().stream()
                    .filter(job -> job.getMemberId().equals(memberId))
                    .mapToInt(job -> job.getFiles().size())
                    .sum();
        }

        @Override
        public List<QuizGenerationJob> findAllUnfinished() {
            return store.values().stream()
                    .filter(QuizGenerationJob::isUnfinished)
                    .toList();
        }

        // 진행 중 동일 요청 중복 방지용 — 그 회원의 PENDING·RUNNING 잡
        @Override
        public List<QuizGenerationJob> findAllUnfinishedByMemberId(String memberId) {
            return store.values().stream()
                    .filter(job -> job.getMemberId().equals(memberId))
                    .filter(QuizGenerationJob::isUnfinished)
                    .toList();
        }

        @Override
        public int markAllUnfinishedAsFailed() {
            return 0;
        }
    }

    static class InMemoryFolderRepository implements QuizFolderRepository {

        // DEV-634 재생성 상태 — 이 페이크는 쓰지 않는다.
        @Override
        public RegenerationState regenerationState(String folderId) {
            return new RegenerationState(null, null);
        }

        @Override
        public boolean claimRegeneration(String folderId, String jobId, java.time.Instant reportCompletedAt) {
            return true;
        }

        @Override
        public void releaseRegeneration(String folderId, String jobId) {
        }

        @Override
        public void markRegenerated(String folderId, java.time.Instant now) {
        }

        private final Map<String, QuizFolder> store = new HashMap<>();
        private final List<String> saveOrder;

        InMemoryFolderRepository(List<String> saveOrder) {
            this.saveOrder = saveOrder;
        }

        InMemoryFolderRepository() {
            this(new ArrayList<>());
        }

        // 지정하면 save가 해당 예외를 던진다 — 폴더 생성 단계의 인프라 실패 재현용
        RuntimeException error;
        // 폴더 생성 단계의 치명 오류(OOM 등) 재현용(DEV-623)
        Error fatal;

        @Override
        public QuizFolder save(QuizFolder folder) {
            if (error != null) {
                throw error;
            }
            if (fatal != null) {
                throw fatal;
            }
            saveOrder.add("folder");
            store.put(folder.getId(), folder);
            return folder;
        }

        @Override
        public void delete(QuizFolder folder) {
            store.remove(folder.getId());
        }

        @Override
        public java.util.List<QuizFolder> findAllByMemberId(String memberId) {
            return store.values().stream()
                    .filter(folder -> folder.isOwnedBy(memberId))
                    .toList();
        }

        @Override
        public Optional<QuizFolder> findById(String folderId) {
            return Optional.ofNullable(store.get(folderId));
        }

        int count() {
            return store.size();
        }
    }

    static class InMemoryTopicRepository implements TopicRepository {

        final List<Topic> saved = new ArrayList<>();
        private final List<String> saveOrder;
        // 지정하면 saveAll 이 해당 예외를 던진다 — 주제 저장 단계의 인프라 실패 재현용
        RuntimeException error;

        InMemoryTopicRepository(List<String> saveOrder) {
            this.saveOrder = saveOrder;
        }

        @Override
        public List<Topic> saveAll(List<Topic> topics) {
            if (error != null) {
                throw error;
            }
            saveOrder.add("topic");
            saved.addAll(topics);
            return topics;
        }

        @Override
        public List<Topic> findAllByFolderId(String folderId) {
            return saved.stream().filter(topic -> topic.getFolderId().equals(folderId)).toList();
        }

        @Override
        public List<String> findIdsByFolderIdIn(List<String> folderIds) {
            return saved.stream().filter(topic -> folderIds.contains(topic.getFolderId())).map(Topic::getId).toList();
        }

        @Override
        public void deleteAllByFolderIdIn(List<String> folderIds) {
            saved.removeIf(topic -> folderIds.contains(topic.getFolderId()));
        }
    }

    static class InMemoryConceptRepository implements ConceptRepository {

        final List<kr.moondeuk.api.review.topic.domain.Concept> saved = new ArrayList<>();
        private final List<String> saveOrder;

        InMemoryConceptRepository(List<String> saveOrder) {
            this.saveOrder = saveOrder;
        }

        @Override
        public List<kr.moondeuk.api.review.topic.domain.Concept> saveAll(
                List<kr.moondeuk.api.review.topic.domain.Concept> concepts) {
            saveOrder.add("concept");
            saved.addAll(concepts);
            return concepts;
        }

        @Override
        public List<kr.moondeuk.api.review.topic.domain.Concept> findAllByTopicIdIn(List<String> topicIds) {
            return saved.stream().filter(concept -> topicIds.contains(concept.getTopicId())).toList();
        }

        @Override
        public void deleteAllByTopicIdIn(List<String> topicIds) {
            saved.removeIf(concept -> topicIds.contains(concept.getTopicId()));
        }
    }

    static class InMemoryContentRepository implements ContentRepository {

        private final Map<String, Content> store = new HashMap<>();

        // 컬럼 하나만 바꾸는 UPDATE 를 흉내 낸다 — 다른 필드는 그대로 둔다
        public void updateLlmInputTokens(String fileId, int llmInputTokens) {
            Content c = store.get(fileId);
            if (c != null) {
                store.put(fileId, Content.reconstitute(c.getId(), c.getMemberId(), c.getName(), c.getFileType(),
                        c.getFileSize(), c.getUrl(), c.getCreatedAt(), c.getNotionPageId(), llmInputTokens));
            }
        }

        @Override
        public Content save(Content content) {
            store.put(content.getId(), content);
            return content;
        }

        @Override
        public Optional<Content> findById(String id) {
            return Optional.ofNullable(store.get(id));
        }

        @Override
        public Optional<Content> findByMemberIdAndNotionPageId(String memberId, String notionPageId) {
            return store.values().stream()
                    .filter(c -> memberId.equals(c.getMemberId()) && notionPageId.equals(c.getNotionPageId()))
                    .findFirst();
        }

        @Override
        public List<Content> findAllByMemberIdAndFileType(String memberId, FileType fileType) {
            return store.values().stream()
                    .filter(c -> memberId.equals(c.getMemberId()) && fileType == c.getFileType())
                    .toList();
        }
    }

    static class InMemoryReviewCardRepository implements kr.moondeuk.api.review.reviewcard.repository.ReviewCardRepository {

        private final Map<String, kr.moondeuk.api.review.reviewcard.domain.ReviewCard> store = new HashMap<>();

        @Override
        public kr.moondeuk.api.review.reviewcard.domain.ReviewCard save(kr.moondeuk.api.review.reviewcard.domain.ReviewCard card) {
            store.put(card.getQuizId(), card);
            return card;
        }

        @Override
        public boolean saveIfDueUnchanged(kr.moondeuk.api.review.reviewcard.domain.ReviewCard card,
                                          java.time.Instant expectedDueAt) {
            kr.moondeuk.api.review.reviewcard.domain.ReviewCard current = store.get(card.getQuizId());
            if (current == null || !current.getDueAt().equals(expectedDueAt)) {
                return false;
            }
            store.put(card.getQuizId(), card);
            return true;
        }

        @Override
        public Optional<kr.moondeuk.api.review.reviewcard.domain.ReviewCard> findByQuizId(String quizId) {
            return Optional.ofNullable(store.get(quizId));
        }

        @Override
        public List<kr.moondeuk.api.review.reviewcard.domain.ReviewCard> findAllByQuizIds(List<String> quizIds) {
            return quizIds.stream().map(store::get).filter(java.util.Objects::nonNull).toList();
        }
    }

    static class InMemoryNotionImageRepository implements NotionImageRepository {

        private final java.util.Map<String, List<NotionImage>> store = new java.util.HashMap<>();

        void put(String fileId, List<NotionImage> images) {
            store.put(fileId, images);
        }

        @Override
        public List<NotionImage> findAllByFileIdOrderByImageOrderAsc(String fileId) {
            return store.getOrDefault(fileId, List.of()).stream()
                    .sorted(java.util.Comparator.comparingInt(NotionImage::getImageOrder))
                    .toList();
        }

        @Override
        public void saveAll(List<NotionImage> images) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteByFileId(String fileId) {
            throw new UnsupportedOperationException();
        }
    }

    // 호출마다 테스트가 준 함수를 실행한다 — 래치로 호출을 잡아 두어 동시성·순서·중간 상태를 관찰한다
    static class GatedLlmClient extends StubLlmClient {

        interface Call {
            List<QuizCommand> apply(QuizSourceDocument source) throws InterruptedException;
        }

        private final Call call;

        GatedLlmClient(Call call) {
            this.call = call;
        }

        @Override
        public List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query) {
            try {
                return call.apply(source);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("대기 중 인터럽트", e);
            }
        }
    }

    static class StubLlmClient implements LlmClient {

        List<QuizCommand> commands = List.of();
        boolean failOnce;
        RuntimeException error;
        QuizSourceDocument lastSource;
        String lastQuery;
        String lastModelId;
        String lastFolderTitleModelId;
        String jobIdSeenInMdc;

        @Override
        public String summarize(String modelId, String systemPrompt, String userPrompt, int maxOutputTokens) {
            throw new UnsupportedOperationException("v4 경로 테스트에서는 사용하지 않는다");
        }

        @Override
        public List<QuizCommand> generateQuizCommandsFromMarkdown(String generationModelId, String markdown,
                                                                  String keywordInstruction) {
            throw new UnsupportedOperationException("v4 경로 테스트에서는 사용하지 않는다");
        }

        @Override
        public List<kr.moondeuk.api.review.generation.application.dto.SegmentImportance> rateSegments(
                String generationModelId, String systemPrompt, String userPrompt, int segmentCount) {
            throw new UnsupportedOperationException("v4 경로 테스트에서는 사용하지 않는다");
        }

        @Override
        public kr.moondeuk.api.review.generation.application.dto.ConceptExtraction extractConcepts(
                String generationModelId, String systemPrompt, String userPrompt) {
            throw new UnsupportedOperationException("v4 경로 테스트에서는 사용하지 않는다");
        }

        @Override
        public String completeStructured(String modelId, String systemPrompt, String userPrompt, String schemaName,
                                         String schemaJson, int maxOutputTokens) {
            throw new UnsupportedOperationException("v4 경로 테스트에서는 사용하지 않는다");
        }

        @Override
        public String transcribeDocument(String modelId, String documentUrl, String systemPrompt,
                                         String userPrompt, int maxOutputTokens) {
            throw new UnsupportedOperationException("v4 경로 테스트에서는 사용하지 않는다");
        }

        // DEV-567 — 지정한 제목 반환. null이면 폴더 제목 생성 실패를 시뮬레이션한다.
        String folderTitle;
        String lastFolderTitleUserPrompt;

        @Override
        public String generateFolderTitle(String modelId, String systemPrompt, String userPrompt) {
            lastFolderTitleModelId = modelId;
            lastFolderTitleUserPrompt = userPrompt;
            if (folderTitle == null) {
                throw new RuntimeException("폴더 제목 생성 실패");
            }
            return folderTitle;
        }

        @Override
        public List<QuizCommand> generateQuizCommands(String modelId, QuizSourceDocument source, String query) {
            lastModelId = modelId;
            lastSource = source;
            lastQuery = query;
            jobIdSeenInMdc = MDC.get("jobId");
            if (error != null) {
                throw error;
            }
            if (failOnce) {
                failOnce = false;
                throw new RuntimeException("LLM 호출 실패");
            }
            return commands;
        }
    }
}
