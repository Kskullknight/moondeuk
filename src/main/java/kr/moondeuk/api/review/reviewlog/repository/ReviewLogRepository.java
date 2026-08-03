package kr.moondeuk.api.review.reviewlog.repository;

import kr.moondeuk.api.review.reviewlog.domain.ReviewLog;

public interface ReviewLogRepository {

    ReviewLog save(ReviewLog log);
}
