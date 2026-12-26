package io.github.ssforu.pin4u.features.places.infra;

import io.github.ssforu.pin4u.features.places.domain.KakaoPayload.Document;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class PlaceRepositoryAdapterImpl {
    private final JdbcTemplate jdbc;

    private static final String UPSERT = """
            INSERT INTO places (external_id, place_name, category_group_code, category_group_name,
                category_name, phone, address_name, road_address_name, x, y, place_url, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
            ON CONFLICT (external_id) DO UPDATE SET
                place_name = excluded.place_name,
                category_group_code = excluded.category_group_code,
                category_group_name = excluded.category_group_name,
                category_name = excluded.category_name,
                phone = excluded.phone,
                address_name = excluded.address_name,
                road_address_name = excluded.road_address_name,
                x = excluded.x, y = excluded.y,
                place_url = excluded.place_url,
                updated_at = excluded.updated_at
            """;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void upsertFromKakao(List<Document> docs) {
        if (docs.isEmpty()) return;

        // 같은 장소는 마지막 결과를 쓰고, 동시 검색도 같은 외부 ID 순서로 잠근다.
        Map<String, Document> unique = new TreeMap<>();
        for (Document doc : docs) unique.put("kakao:" + doc.id(), doc);
        var rows = unique.entrySet().stream().map(entry -> {
            Document d = entry.getValue();
            return new Object[]{
                    entry.getKey(), safe(d.place_name()), safe(d.category_group_code()),
                    safe(d.category_group_name()), safe(d.category_name()), safe(d.phone()),
                    safe(d.address_name()), safe(d.road_address_name()), d.x(), d.y(), safe(d.place_url())
            };
        }).toList();
        jdbc.batchUpdate(UPSERT, rows);
    }

    private static String safe(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}
