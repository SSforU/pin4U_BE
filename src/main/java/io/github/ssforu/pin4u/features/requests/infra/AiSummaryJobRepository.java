package io.github.ssforu.pin4u.features.requests.infra;

import io.github.ssforu.pin4u.features.requests.domain.AiSummaryJob;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface AiSummaryJobRepository extends JpaRepository<AiSummaryJob, Long> {
    Optional<AiSummaryJob> findByRequestSlug(String requestSlug);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AiSummaryJob> findByRequestSlugAndStatusAndAttempts(
            String requestSlug, AiSummaryJob.Status status, int attempts);
}
