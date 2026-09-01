package kr.moondeuk.api.billing.infrastructure.persistence;

import kr.moondeuk.api.billing.domain.repository.GenerationUsageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class JpaGenerationUsageRepository implements GenerationUsageRepository {

    private final GenerationUsageJpaRepository jpa;

    @Override
    public int findFileCount(String memberId, String periodKey) {
        return jpa.findFileCount(memberId, periodKey).orElse(0);
    }

    @Override
    @Transactional
    public void addFileCount(String memberId, String periodKey, int fileCount) {
        jpa.addFileCount(memberId, periodKey, fileCount);
    }

    @Override
    @Transactional
    public boolean tryReserve(String memberId, String periodKey, int fileCount, int limit) {
        // 단일 요청이 한도를 넘으면 조건부 UPDATE가 영원히 0행이므로 미리 거른다.
        if (fileCount > limit) {
            return false;
        }
        jpa.ensureRow(memberId, periodKey);
        return jpa.reserveWithinLimit(memberId, periodKey, fileCount, limit) > 0;
    }

    @Override
    @Transactional
    public void releaseFileCount(String memberId, String periodKey, int fileCount) {
        jpa.releaseFileCount(memberId, periodKey, fileCount);
    }
}
