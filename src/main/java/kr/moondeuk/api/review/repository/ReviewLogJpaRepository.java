package kr.moondeuk.api.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;

interface ReviewLogJpaRepository extends JpaRepository<ReviewLogJpaEntity, String> {
}
