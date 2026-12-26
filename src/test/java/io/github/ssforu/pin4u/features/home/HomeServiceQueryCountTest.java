package io.github.ssforu.pin4u.features.home;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ssforu.pin4u.TestcontainersConfiguration;
import io.github.ssforu.pin4u.features.home.application.HomeService;
import io.github.ssforu.pin4u.features.requests.infra.RequestRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@Tag("integration")
@SpringBootTest(properties = {
    "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Import(TestcontainersConfiguration.class)
class HomeServiceQueryCountTest {

    @Autowired
    private HomeService homeService;

    @Autowired
    private EntityManagerFactory emf;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RequestRepository requests;

    private Statistics stats;

    @BeforeEach
    void setUp() {
        stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);

        jdbc.execute("DELETE FROM request_place_aggregates");
        jdbc.execute("DELETE FROM requests");
        jdbc.execute("DELETE FROM stations");
        jdbc.execute(
                "INSERT INTO users (id, nickname, preference_text, created_at, updated_at) "
                        + "VALUES (999, 'test-user', 'test', now(), now()) ON CONFLICT (id) DO NOTHING");

        for (int i = 1; i <= 20; i++) {
            String slug = "test-slug-" + i;
            String stCode = "S" + (1000 + i);
            jdbc.update("""
                    INSERT INTO stations (code, name, line, lat, lng)
                    VALUES (?, ?, '2호선', 37.4979, 127.0276)
                    """, stCode, "테스트역" + i);
            jdbc.update(
                    "INSERT INTO requests (slug, station_code, owner_user_id, request_message, created_at) "
                            + "VALUES (?, ?, ?, ?, now())",
                    slug, stCode, 999L, "msg-" + i);
        }
    }

    @Test
    @DisplayName("서로 다른 역 20개가 있는 개인 지도도 다섯 번만 조회한다")
    void dashboardLoadsAllStationsInOneQuery() {
        stats.clear();
        var response = homeService.dashboard(999L);
        assertThat(response.items()).hasSize(20);
        assertThat(response.items()).extracting(item -> item.station_name()).doesNotContainNull().doesNotHaveDuplicates();
        assertThat(stats.getPrepareStatementCount()).isEqualTo(5);
    }

    @Test
    @Transactional
    void representativeLoadsOnlyTheEarliestRequest() {
        var id = jdbc.queryForObject("""
                INSERT INTO groups (slug,name,owner_user_id) VALUES ('query-it','테스트 그룹',999) RETURNING id
                """, Long.class);
        jdbc.update("""
                UPDATE requests SET group_id=?, station_code='S1001',
                    created_at=CASE WHEN slug='test-slug-18' THEN now()-interval '1 day' ELSE now() END
                WHERE owner_user_id=999
                """, id);
        stats.clear();
        var first = requests.findFirstByGroupIdOrderByCreatedAtAscIdAsc(id).orElseThrow();
        assertThat(first.getSlug()).isEqualTo("test-slug-18");
        assertThat(stats.getEntityLoadCount()).isOne();
    }
}
