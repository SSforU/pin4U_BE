// src/main/java/io/github/ssforu/pin4u/features/places/infra/PlaceSummaryRepository.java
package io.github.ssforu.pin4u.features.places.infra;

import io.github.ssforu.pin4u.features.places.domain.PlaceSummary;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface PlaceSummaryRepository extends JpaRepository<PlaceSummary, Long> {
    // PK(=place_id)로 조회 — 기본 findById(Long)와 동일 목적
    Optional<PlaceSummary> findByPlace_Id(Long placeId);

    // 편의: 외부ID만 있을 때 한 방에 조회
    Optional<PlaceSummary> findByPlace_ExternalId(String externalId);

    @Modifying
    @Query(value = """
            INSERT INTO place_summaries (place_id, external_id, summary_text, evidence, updated_at)
            VALUES (:placeId, (SELECT external_id FROM places WHERE id=:placeId),
                    :summaryText, 'AI Generated based on basic info', now())
            ON CONFLICT (place_id) DO NOTHING
            """, nativeQuery = true)
    void insertIfAbsent(@Param("placeId") Long placeId, @Param("summaryText") String summaryText);
}
