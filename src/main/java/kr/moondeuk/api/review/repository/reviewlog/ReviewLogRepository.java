package kr.moondeuk.api.review.repository.reviewlog;

import kr.moondeuk.api.review.domain.ReviewLog;

public interface ReviewLogRepository {

    ReviewLog save(ReviewLog log);
}
