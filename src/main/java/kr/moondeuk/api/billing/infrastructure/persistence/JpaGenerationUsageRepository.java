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
}
