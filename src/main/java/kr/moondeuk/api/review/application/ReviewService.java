package kr.moondeuk.api.review.application;

import kr.moondeuk.api.connection.domain.NotionConnection;
import kr.moondeuk.api.connection.domain.repository.NotionConnectionRepository;
import kr.moondeuk.api.connection.domain.repository.NotionPageRepository;
import kr.moondeuk.api.connection.exception.ConnectionAccessDeniedException;
import kr.moondeuk.api.connection.exception.ConnectionNotFoundException;
import kr.moondeuk.api.connection.exception.ConnectionRevokedException;
import kr.moondeuk.api.connection.exception.NotionPageNotFoundException;
import kr.moondeuk.api.review.application.dto.GenerateReviewQuery;
import kr.moondeuk.api.review.application.dto.ReviewResult;
import kr.moondeuk.api.review.application.dto.StartedJob;
import kr.moondeuk.api.review.domain.QuizGenerationJob;
import kr.moondeuk.api.review.domain.repository.QuizGenerationJobRepository;
import kr.moondeuk.api.review.exception.QuizGenerationJobNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ReviewService {

    private final NotionConnectionRepository connectionRepository;
    private final NotionPageRepository pageRepository;
    private final QuizGenerationJobRepository jobRepository;
    private final NotionQuizGenerationService generationService;

    public ReviewResult generateReview(GenerateReviewQuery query) {
        return null;
    }

    // 검증은 원자적 — 하나라도 실패하면 잡을 전혀 만들지 않는다.
    // 트랜잭션을 걸지 않아 각 save가 즉시 커밋되고, 그 뒤에 비동기를 발사해도 잡 조회 레이스가 없다.
    public List<StartedJob> startNotionGeneration(String memberId, String connectionId,
                                                  List<String> notionPageIds) {
        NotionConnection connection = connectionRepository.findById(connectionId)
                .orElseThrow(() -> new ConnectionNotFoundException(connectionId));
        if (!connection.isOwnedBy(memberId)) {
            throw new ConnectionAccessDeniedException();
        }
        if (!connection.isActive()) {
            throw new ConnectionRevokedException();
        }
        if (notionPageIds == null || notionPageIds.isEmpty()) {
            throw new IllegalArgumentException("notionPageIds는 비어 있을 수 없습니다.");
        }
        for (String notionPageId : notionPageIds) {
            pageRepository.findByConnectionIdAndNotionPageId(connectionId, notionPageId)
                    .orElseThrow(() -> new NotionPageNotFoundException(notionPageId));
        }

        List<StartedJob> started = notionPageIds.stream()
                .map(notionPageId -> {
                    QuizGenerationJob job = jobRepository.save(
                            QuizGenerationJob.start(memberId, connectionId, notionPageId));
                    return new StartedJob(notionPageId, job.getId(), job.getStatus());
                })
                .toList();

        started.forEach(job -> generationService.generateAsync(job.jobId()));
        return started;
    }

    public QuizGenerationJob getJob(String memberId, String jobId) {
        QuizGenerationJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new QuizGenerationJobNotFoundException(jobId));
        if (!job.isOwnedBy(memberId)) {
            throw new ConnectionAccessDeniedException();
        }
        return job;
    }
}
