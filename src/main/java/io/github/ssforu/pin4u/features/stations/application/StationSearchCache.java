package io.github.ssforu.pin4u.features.stations.application;

import io.github.ssforu.pin4u.features.stations.dto.StationDtos.StationItem;
import io.github.ssforu.pin4u.features.stations.infra.StationRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class StationSearchCache {
    private final StationRepository stations;

    // 응답을 자르기 전 후보만 공유한다. 전체 검색 건수를 계산할 필요는 없다.
    @Cacheable(value = "stations", unless = "#result.isEmpty()")
    @Transactional(readOnly = true)
    public List<StationItem> findCandidates(String keyword) {
        return stations.findByNameContainingIgnoreCase(keyword, PageRequest.of(0, 50)).stream()
                .map(s -> new StationItem(s.getCode(), s.getName(), s.getLine(), s.getLat(), s.getLng()))
                .toList();
    }
}
