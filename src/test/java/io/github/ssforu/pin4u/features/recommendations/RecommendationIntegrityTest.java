package io.github.ssforu.pin4u.features.recommendations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ssforu.pin4u.TestcontainersConfiguration;
import io.github.ssforu.pin4u.common.auth.AuthTokenProvider;
import io.github.ssforu.pin4u.features.RecommendationFixture;
import jakarta.servlet.http.Cookie;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RecommendationIntegrityTest {

    @Autowired MockMvc mvc;
    @Autowired AuthTokenProvider auth;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    private RecommendationFixture data;
    private String url;

    @BeforeEach
    void seed() {
        data = RecommendationFixture.create(jdbc);
        url = "/api/requests/" + data.slug() + "/recommendations";
    }

    @Test
    void duplicateSubmissionsSaveOneNoteAndDoNotTriggerSummary() throws Exception {
        var same = item(data.first(), UUID.randomUUID());
        var results = race(i -> List.of(same));
        assertThat(total(results, "saved")).isEqualTo(1);
        assertThat(total(results, "conflicts")).isEqualTo(7);
        assertThat(submit(List.of(same)).at("/totals/conflicts").asInt()).isOne();
        checkCounts(data.first(), 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_summary_job WHERE request_slug=?",
                Integer.class, data.slug())).isZero();
    }

    @Test
    void reversedBatchesProduceExactCountsForBothPlaces() throws Exception {
        var results = race(i -> {
            var guest = UUID.randomUUID();
            var a = item(data.first(), guest);
            var b = item(data.second(), guest);
            return i % 2 == 0 ? List.of(a, b) : List.of(b, a);
        });
        assertThat(total(results, "saved")).isEqualTo(16);
        for (String place : List.of(data.first(), data.second())) {
            checkCounts(place, 8);
            List<Integer> reported = new ArrayList<>();
            for (var result : results) {
                for (var saved : result.path("saved")) {
                    if (place.equals(saved.path("external_id").asText())) {
                        reported.add(saved.path("recommended_count").asInt());
                    }
                }
            }
            assertThat(reported).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8);
        }
    }

    @Test
    void invalidAndRepeatedItemsAreClassifiedSeparately() throws Exception {
        var valid = item(data.first(), UUID.randomUUID());
        jdbc.update("UPDATE places SET y='37.6' WHERE external_id=?", data.second());
        var result = submit(Arrays.asList(valid, valid, null, item(data.second(), UUID.randomUUID()), item(data.first(), "1-1-1-1-1"),
                Map.of("external_id", data.first(), "recommender_nickname", "테스트",
                        "guest_id", UUID.randomUUID(), "tags", List.of("맛집")),
                item("kakao:absent", UUID.randomUUID())));
        assertThat(result.at("/totals/saved").asInt()).isOne();
        assertThat(result.at("/totals/conflicts").asInt()).isOne();
        assertThat(result.at("/totals/invalid").asInt()).isEqualTo(3);
        assertThat(result.at("/totals/not_found").asInt()).isOne();
        assertThat(result.at("/totals/out_of_radius").asInt()).isOne();
        checkCounts(data.first(), 1);
    }

    @Test
    void failedCountUpdateRollsBackTheWholeBatchAndHidesErrorDetails() throws Exception {
        submit(List.of(item(data.second(), UUID.randomUUID())));
        jdbc.update("UPDATE request_place_aggregates SET recommended_count=? WHERE request_id=?",
                Integer.MAX_VALUE, data.slug());
        var items = List.of(item(data.first(), UUID.randomUUID()), item(data.second(), UUID.randomUUID()));
        var bytes = mvc.perform(post(url).cookie(new Cookie("uid", auth.issueToken(921L)))
                        .contentType("application/json").content(mapper.writeValueAsBytes(Map.of("items", items))))
                .andExpect(status().isInternalServerError()).andReturn().getResponse().getContentAsByteArray();
        assertThat(mapper.readTree(bytes).at("/error/message").asText()).isEqualTo("recommendation save failed");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM request_place_aggregates WHERE request_id=?",
                Integer.class, data.slug())).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM recommendation_notes n JOIN request_place_aggregates a ON a.id=n.rpa_id
                WHERE a.request_id=?
                """, Integer.class, data.slug())).isOne();
    }

    @Test
    void cookieRequired() throws Exception {
        mvc.perform(post(url).contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
    }

    private Map<String, Object> item(String place, Object guest) {
        return Map.of("external_id", place, "recommender_nickname", "테스트",
                "guest_id", guest, "tags", List.of("핫플"));
    }

    private JsonNode submit(List<?> items) throws Exception {
        var bytes = mvc.perform(post(url).cookie(new Cookie("uid", auth.issueToken(921L)))
                        .contentType("application/json").content(mapper.writeValueAsBytes(Map.of("items", items))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        return mapper.readTree(bytes).path("data");
    }

    private List<JsonNode> race(IntFunction<List<?>> items) throws Exception {
        var start = new CyclicBarrier(8);
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<JsonNode>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var batch = items.apply(i);
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return submit(batch);
                }));
            }
            List<JsonNode> results = new ArrayList<>();
            for (var response : futures) results.add(response.get(15, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private int total(List<JsonNode> results, String key) {
        return results.stream().mapToInt(r -> r.at("/totals/" + key).asInt()).sum();
    }

    private void checkCounts(String place, int expected) {
        var counts = jdbc.queryForMap("""
                SELECT a.recommended_count, count(n.id) AS notes, count(DISTINCT n.guest_id) AS guests
                FROM request_place_aggregates a JOIN places p ON a.place_id=p.id
                LEFT JOIN recommendation_notes n ON a.id=n.rpa_id
                WHERE a.request_id=? AND p.external_id=? GROUP BY a.id
                """, data.slug(), place);
        assertThat(counts).containsEntry("recommended_count", expected)
                .containsEntry("notes", (long) expected).containsEntry("guests", (long) expected);
    }
}
