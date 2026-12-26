package io.github.ssforu.pin4u.features.stations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ssforu.pin4u.TestcontainersConfiguration;
import io.github.ssforu.pin4u.features.stations.application.StationService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

@Tag("integration")
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@Import(TestcontainersConfiguration.class)
class StationCacheLimitTest {
    @Autowired StationService stations;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory emf;

    @Test
    void cachedCandidatesRespectEveryLimitAndNeverBypassValidation() {
        jdbc.execute("""
                INSERT INTO stations(code,name,line,lat,lng)
                SELECT 'C' || (1000 + i), '교차검색' || i, '2호선', 37.4979, 127.0276
                FROM generate_series(1,51) AS i ON CONFLICT (code) DO NOTHING
                """);
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        var first = stations.search("교차검색", 1);
        var all = stations.search("  교차검색 ", 50);
        assertThat(first.count()).isOne();
        assertThat(all.items()).hasSize(50).startsWith(first.items().get(0));
        assertThat(stations.search("교차검색", 2).count()).isEqualTo(2);
        assertThatThrownBy(() -> stations.search("교차검색", 0)).isInstanceOf(ResponseStatusException.class);
        assertThat(stats.getPrepareStatementCount()).isOne();
    }
}
