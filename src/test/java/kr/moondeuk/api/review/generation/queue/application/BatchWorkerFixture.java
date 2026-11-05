package kr.moondeuk.api.review.generation.queue.application;

import java.util.List;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.content.domain.FileType;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.generation.domain.sentence.FragmentSplitter.Fragment;
import kr.moondeuk.api.review.generation.queue.domain.GenerationBatch;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunk;
import kr.moondeuk.api.review.generation.queue.domain.GenerationChunking;
import kr.moondeuk.api.review.generation.queue.repository.GenerationBatchRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkRepository;
import kr.moondeuk.api.review.generation.queue.repository.GenerationChunkingRepository;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.quiz.domain.QuizFolder;
import kr.moondeuk.api.review.quiz.repository.QuizFolderRepository;

// ④·⑤ 워커 테스트 공용(DEV-694) — 생성 중 폴더·잡, 청킹이 끝난 파일(청크 1개), 개념을 뽑은 청크(묶음 1개, 개념 "TCP" 하나).
final class BatchWorkerFixture {

    static final String TEXT = "TCP 는 연결형 프로토콜이다.";
    static final List<Fragment> SENTENCES = List.of(new Fragment(0, 0, "p7", TEXT));

    private BatchWorkerFixture() {
    }

    static QuizGenerationJob seed(QuizGenerationJobRepository jobRepository, QuizFolderRepository folderRepository,
                                  ContentRepository contents, GenerationChunkingRepository chunkings,
                                  GenerationChunkRepository chunks, GenerationBatchRepository batches) {
        QuizGenerationJob job = QuizGenerationJob.start("member-1", "1주차",
                List.of(new QuizGenerationJob.JobFile("file-1", "a.pdf", 1)));
        job.useQueuePipeline();
        job.run();
        QuizFolder folder = QuizFolder.createEmpty("member-1", "1주차", List.of(), job.getId());
        folderRepository.save(folder);
        job.attachFolder(folder.getId());
        jobRepository.save(job);
        contents.save(Content.create("file-1", "member-1", "a.pdf", FileType.PDF, 10L, "s3://a"));
        chunkings.insert(GenerationChunking.preparing("c-1", job.getId(), "file-1"));
        chunkings.startWindows("c-1", 1, GenerationChunking.Status.TRANSCRIBING);
        chunkings.advance("c-1", 0, 1, "{}", 1, 1, GenerationChunking.Status.CHUNKED);
        chunks.insertAll(List.of(GenerationChunk.pending("ch-1", job.getId(), "file-1", 1, TEXT,
                QueueJson.write(SENTENCES))));
        chunks.markConcepted("ch-1", "TCP", null, "FACT", null, 1);
        batches.insertAll(List.of(GenerationBatch.pending("b-1", "ch-1", job.getId(), "file-1", 0,
                QueueJson.write(List.of(new QueueJson.BatchConcept("k-1", 1, "TCP", "연결형"))))));
        return job;
    }

    static final String GENERATED = """
            {"quizzes":[{"conceptIndex":1,"question":"TCP 의 연결 방식은?","answer":"연결형",
              "choices":["연결형","비연결형","무상태","브로드캐스트"],"negative":false,"evidence":"TCP 는 연결형 프로토콜이다."}]}
            """;
}
