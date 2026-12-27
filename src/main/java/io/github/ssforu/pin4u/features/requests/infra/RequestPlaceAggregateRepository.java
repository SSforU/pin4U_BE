package io.github.ssforu.pin4u.features.requests.infra;

import io.github.ssforu.pin4u.features.requests.domain.RequestPlaceAggregate;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RequestPlaceAggregateRepository extends JpaRepository<RequestPlaceAggregate, Long> {

    Optional<RequestPlaceAggregate> findByRequestIdAndPlaceId(String requestId, Long placeId);

    interface SummaryTarget {
        Long getPlaceId();
        String getPlaceName();
        String getCategoryName();
    }

    @Query("""
            select p.id as placeId, p.placeName as placeName, p.categoryName as categoryName
              from RequestPlaceAggregate a join Place p on a.placeId = p.id
             where a.requestId = :requestId
               and not exists (select s.id from PlaceSummary s where s.id = p.id)
             order by p.id
            """)
    List<SummaryTarget> findMissingSummaries(@Param("requestId") String requestId);

    interface SumRow {
        String getRequestId();
        Long getTotal();
    }

    @Query("""
           select a.requestId as requestId, sum(a.recommendedCount) as total
             from RequestPlaceAggregate a
            where a.requestId in :requestIds
            group by a.requestId
           """)
    List<SumRow> sumByRequestIds(@Param("requestIds") List<String> requestIds);

    @Query("""
           select coalesce(sum(a.recommendedCount), 0)
             from RequestPlaceAggregate a
            where a.requestId = :requestId
           """)
    Long sumByRequestId(@Param("requestId") String requestId);

    @Modifying
    @Query(value = """
           INSERT INTO request_place_aggregates
               (request_id, place_id, recommended_count, first_recommended_at, last_recommended_at, version)
           VALUES (:requestId, :placeId, 0, now(), now(), 0)
           ON CONFLICT (request_id, place_id) DO NOTHING
           """, nativeQuery = true)
    void insertIfAbsent(@Param("requestId") String requestId, @Param("placeId") Long placeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from RequestPlaceAggregate a where a.requestId = :requestId and a.placeId = :placeId")
    RequestPlaceAggregate lockByRequestAndPlace(@Param("requestId") String requestId, @Param("placeId") Long placeId);
}
