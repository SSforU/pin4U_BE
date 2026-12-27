package io.github.ssforu.pin4u.features;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public record RecommendationFixture(String slug, String first, String second) {
    public static RecommendationFixture create(JdbcTemplate jdbc) {
        var slug = "it-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id,nickname,preference_text,created_at,updated_at)
                VALUES (921,'테스트','카페',now(),now()) ON CONFLICT (id) DO NOTHING
                """);
        jdbc.update("""
                INSERT INTO stations (code,name,line,lat,lng)
                VALUES ('T0921','테스트역','2호선',37.4979,127.0276) ON CONFLICT (code) DO NOTHING
                """);
        jdbc.update("""
                INSERT INTO requests (slug,station_code,owner_user_id,request_message,created_at)
                VALUES (?,'T0921',921,'테스트',now())
                """, slug);
        return new RecommendationFixture(slug, place(jdbc), place(jdbc));
    }

    private static String place(JdbcTemplate jdbc) {
        String id = UUID.randomUUID().toString().substring(0, 12);
        jdbc.update("""
                INSERT INTO places (external_id,id_old,place_name,category_name,x,y,created_at,updated_at)
                VALUES (?,?,'테스트 카페','카페','127.0276','37.4979',now(),now())
                """, "kakao:" + id, id);
        return "kakao:" + id;
    }
}
