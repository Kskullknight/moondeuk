package kr.moondeuk.api.review.repository;

import kr.moondeuk.api.review.domain.ReviewLog;

public interface ReviewLogRepository {

    ReviewLog save(ReviewLog log);
}
