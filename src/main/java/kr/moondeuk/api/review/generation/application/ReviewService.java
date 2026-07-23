package kr.moondeuk.api.review.generation.application;

import kr.moondeuk.api.content.domain.Content;
import kr.moondeuk.api.review.generation.exception.ContentAccessDeniedException;
import kr.moondeuk.api.review.generation.exception.ContentNotFoundException;
import kr.moondeuk.api.content.repository.ContentRepository;
import kr.moondeuk.api.review.generation.application.dto.StartedJob;
import kr.moondeuk.api.review.generation.domain.QuizGenerationJob;
import kr.moondeuk.api.review.quiz.domain.SourceType;
import kr.moondeuk.api.review.generation.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.generation.exception.QuizGenerationJobNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ContentRepository contentRepository;
    private final QuizGenerationJobRepository jobRepository;
    private final QuizGenerationService generationService;

    // 이미 업로드된 file(콘텐츠)들로부터 퀴즈 생성을 시작한다. 업로드·노션 fetch는 content 도메인 책임.
    // 검증은 원자적 — 하나라도 실패하면 잡을 전혀 만들지 않는다.
    // 트랜잭션을 걸지 않아 각 save가 즉시 커밋되고, 그 뒤에 비동기를 발사해도 잡 조회 레이스가 없다.
    public List<StartedJob> startGeneration(String memberId, List<String> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            throw new IllegalArgumentException("fileIds는 비어 있을 수 없습니다.");
        }
        for (String fileId : fileIds) {
            Content content = contentRepository.findById(fileId)
                    .orElseThrow(() -> new ContentNotFoundException(fileId));
            if (!content.isOwnedBy(memberId)) {
                throw new ContentAccessDeniedException();
            }
        }

        List<StartedJob> started = fileIds.stream()
                .map(fileId -> {
                    QuizGenerationJob job = jobRepository.save(
                            QuizGenerationJob.start(memberId, SourceType.FILE, fileId));
                    return new StartedJob(fileId, job.getId(), job.getStatus());
                })
                .toList();

        started.forEach(job -> generationService.generateAsync(job.jobId()));
        return started;
    }

    public QuizGenerationJob getJob(String memberId, String jobId) {
        QuizGenerationJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new QuizGenerationJobNotFoundException(jobId));
        if (!job.isOwnedBy(memberId)) {
            throw new ContentAccessDeniedException();
        }
        return job;
    }
}
