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
    public int findFileCount(String memberId, String usageMonth) {
        return jpa.findFileCount(memberId, usageMonth).orElse(0);
    }

    @Override
    @Transactional
    public void addFileCount(String memberId, String usageMonth, int fileCount) {
        jpa.addFileCount(memberId, usageMonth, fileCount);
    }
}
