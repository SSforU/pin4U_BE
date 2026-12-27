package io.github.ssforu.pin4u.features.stations.application;

import io.github.ssforu.pin4u.features.stations.dto.StationDtos.SearchResponse;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class StationServiceImpl implements StationService {

    private final StationSearchCache cache;

    @Override
    public SearchResponse search(String q, int limit) {
        String key = normalizeKey(q);
        if (key.length() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "q too long");
        if (key.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "q is required");
        if (limit < 1 || limit > 50) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and 50");

        var candidates = cache.findCandidates(key);
        var items = candidates.subList(0, Math.min(limit, candidates.size()));
        return new SearchResponse(items, items.size());
    }

    public static String normalizeKey(String q) {
        return q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
    }
}
