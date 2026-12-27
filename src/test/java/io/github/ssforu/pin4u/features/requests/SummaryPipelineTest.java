package io.github.ssforu.pin4u.features.requests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.ssforu.pin4u.TestcontainersConfiguration;
import io.github.ssforu.pin4u.common.auth.AuthTokenProvider;
import io.github.ssforu.pin4u.features.RecommendationFixture;
import io.github.ssforu.pin4u.features.requests.application.AiSummaryServiceImpl;
import io.github.ssforu.pin4u.features.requests.application.AiSummaryTxHelper;
import io.github.ssforu.pin4u.features.requests.application.AiSummaryWorker;
import io.github.ssforu.pin4u.features.requests.application.RequestPlaceNotesService;
import io.github.ssforu.pin4u.features.requests.application.SummaryClient;
import io.github.ssforu.pin4u.features.requests.domain.AiSummaryJob;
import io.github.ssforu.pin4u.features.requests.dto.RequestPlaceNotesDtos.CreateRequest;
import io.github.ssforu.pin4u.features.requests.dto.RequestPlaceNotesDtos.PlaceItem;
import io.github.ssforu.pin4u.features.requests.infra.AiSummaryJobRepository;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("integration")
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "app.ai.enabled=true", "app.ai.openai.api-key=",
        "app.http.openai.response-timeout=2s",
        "resilience4j.retry.instances.summary.max-attempts=2",
        "resilience4j.retry.instances.summary.wait-duration=10ms"
})
@Import(TestcontainersConfiguration.class)
class SummaryPipelineTest {
    static final MockWebServer server = new MockWebServer();

    @DynamicPropertySource
    static void localServer(DynamicPropertyRegistry properties) {
        properties.add("app.ai.openai.base-url", () -> server.url("/v1").toString());
    }

    @AfterAll
    static void close() throws IOException {
        server.shutdown();
    }

    @Autowired RequestPlaceNotesService requests;
    @Autowired AiSummaryWorker worker;
    @Autowired AiSummaryTxHelper summaryTransactions;
    @Autowired AiSummaryJobRepository jobs;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired CircuitBreakerRegistry breakers;
    @Autowired TransactionTemplate transactions;
    @Autowired AuthTokenProvider auth;
    @Autowired ObjectMapper mapper;
    private RecommendationFixture data;
    private int calls;

    @BeforeEach
    void seed() {
        breakers.circuitBreaker("openai").reset();
        data = RecommendationFixture.create(jdbc);
        calls = server.getRequestCount();
    }

    @Test
    void publicRequestCreationWithoutPlacesSkipsHttpCall() throws Exception {
        var bytes = mvc.perform(post("/api/requests").cookie(new Cookie("uid", auth.issueToken(921L)))
                        .contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("station_code", "T0921", "request_message", "카페"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray();
        String slug = mapper.readTree(bytes).at("/data/request/slug").asText();
        assertThat(slug).isNotBlank();
        assertThat(completed(slug).getStatus()).isEqualTo(AiSummaryJob.Status.SKIPPED);
        assertThat(server.getRequestCount()).isEqualTo(calls);
    }

    @Test
    void temporaryFailureRetriesInsideOneJobAndPersistsValidSummary() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(response("조용한 카페"));
        var slug = create(data.first());
        var job = completed(slug);
        assertThat(job.getStatus()).isEqualTo(AiSummaryJob.Status.SUCCEEDED);
        assertThat(job.getAttempts()).isOne();
        assertThat(server.getRequestCount() - calls).isEqualTo(2);
        assertThat(summaryCount(slug)).isOne();
        mvc.perform(get("/api/requests/{slug}/summary-status", slug)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.attempts").value(1))
                .andExpect(jsonPath("$.data.lastError").doesNotExist());
    }

    @Test
    void permanentFailureDoesNotRetryAndRecoveryOnlyProcessesMissingPlace() throws Exception {
        server.enqueue(response("첫 요약"));
        server.enqueue(new MockResponse().setResponseCode(400).setBody("private failure"));
        var slug = create(data.first(), data.second());
        var failed = completed(slug);
        assertThat(failed.getStatus()).isEqualTo(AiSummaryJob.Status.FAILED);
        assertThat(failed.getLastError()).isEqualTo("SUMMARY_UNAVAILABLE");
        assertThat(summaryCount(slug)).isOne();
        worker.execute(slug, false);
        assertThat(server.getRequestCount() - calls).isEqualTo(2);

        server.enqueue(response("복구된 요약"));
        worker.execute(slug, true);
        worker.execute(slug, true);
        assertThat(server.getRequestCount() - calls).isEqualTo(3);
        assertThat(completed(slug).getAttempts()).isEqualTo(2);
        assertThat(completed(slug).getStatus()).isEqualTo(AiSummaryJob.Status.SUCCEEDED);
        assertThat(completed(slug).getLastError()).isNull();
        assertThat(summaryCount(slug)).isEqualTo(2);
    }

    @Test
    void invalidOutputIsNeverStoredAndAttemptsAreBounded() throws Exception {
        server.enqueue(response("가".repeat(61)));
        server.enqueue(response("두\n줄"));
        server.enqueue(response("  "));
        var slug = create(data.first());
        assertThat(completed(slug).getStatus()).isEqualTo(AiSummaryJob.Status.FAILED);
        for (int i = 0; i < 3; i++) worker.execute(slug, true);
        assertThat(completed(slug).getAttempts()).isEqualTo(3);
        assertThat(server.getRequestCount() - calls).isEqualTo(3);
        assertThat(summaryCount(slug)).isZero();
    }

    @Test
    void openCircuitAndEmptyTargetsMakeNoHttpCall() {
        var breaker = breakers.circuitBreaker("openai");
        breaker.transitionToOpenState();
        try {
            assertThat(completed(create(data.first())).getStatus()).isEqualTo(AiSummaryJob.Status.FAILED);
            assertThat(completed(create()).getStatus()).isEqualTo(AiSummaryJob.Status.SKIPPED);
            assertThat(server.getRequestCount()).isEqualTo(calls);
        } finally {
            breaker.reset();
        }
    }

    @Test
    void rolledBackRequestLeavesNoJobAndStaleAttemptRequiresExplicitRecovery() {
        var rolledBack = transactions.execute(tx -> {
            var slug = create(data.first());
            tx.setRollbackOnly();
            return slug;
        });
        assertThat(jobs.findByRequestSlug(rolledBack)).isEmpty();

        String slug = data.slug();
        jdbc.update("INSERT INTO ai_summary_job (request_slug,status,attempts) VALUES (?, 'RUNNING', 1)", slug);
        worker.execute(slug, true);
        assertThat(jobs.findByRequestSlug(slug).orElseThrow().getAttempts()).isOne();
        jdbc.update("UPDATE ai_summary_job SET updated_at=now()-interval '31 minutes' WHERE request_slug=?", slug);
        worker.execute(slug, false);
        assertThat(jobs.findByRequestSlug(slug).orElseThrow().getAttempts()).isOne();
        worker.execute(slug, true);
        assertThat(completed(slug).getAttempts()).isEqualTo(2);
        assertThat(server.getRequestCount()).isEqualTo(calls);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlyCurrentAttemptMaySaveTheSummary(boolean oldFinishesFirst) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(400));
        String slug = create(data.first());
        assertThat(completed(slug).getStatus()).isEqualTo(AiSummaryJob.Status.FAILED);
        var started = new CountDownLatch(2);
        var oldStarted = new CountDownLatch(1);
        var releaseOld = new CountDownLatch(1);
        var releaseNew = new CountDownLatch(1);
        var client = mock(SummaryClient.class);
        when(client.complete(anyMap())).thenAnswer(call -> {
            boolean old = oldStarted.getCount() == 1;
            oldStarted.countDown();
            started.countDown();
            assertThat((old ? releaseOld : releaseNew).await(10, TimeUnit.SECONDS)).isTrue();
            return old ? "이전 실행" : "현재 실행";
        });
        var service = new AiSummaryServiceImpl(client, summaryTransactions);
        ReflectionTestUtils.setField(service, "aiEnabled", true);
        var runner = new AiSummaryWorker(jdbc, service);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var old = pool.submit(() -> runner.execute(slug, true));
            assertThat(oldStarted.await(10, TimeUnit.SECONDS)).isTrue();
            jdbc.update("UPDATE ai_summary_job SET updated_at=now()-interval '31 minutes' WHERE request_slug=?", slug);
            var current = pool.submit(() -> runner.execute(slug, true));
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            if (oldFinishesFirst) {
                releaseOld.countDown();
                old.get(10, TimeUnit.SECONDS);
                assertThat(summaryCount(slug)).isZero();
                assertThat(jobs.findByRequestSlug(slug).orElseThrow().getStatus()).isEqualTo(AiSummaryJob.Status.RUNNING);
            }
            releaseNew.countDown();
            current.get(10, TimeUnit.SECONDS);
            releaseOld.countDown();
            old.get(10, TimeUnit.SECONDS);
            assertThat(summaryCount(slug)).isOne();
            assertThat(jdbc.queryForObject("SELECT summary_text FROM place_summaries WHERE external_id=?",
                    String.class, data.first())).isEqualTo("현재 실행");
            assertThat(completed(slug).getStatus()).isEqualTo(AiSummaryJob.Status.SUCCEEDED);
            assertThat(completed(slug).getAttempts()).isEqualTo(3);
        } finally {
            releaseOld.countDown();
            releaseNew.countDown();
            pool.shutdownNow();
        }
    }

    private String create(String... ids) {
        var items = List.of(ids).stream().map(id -> new PlaceItem(jdbc.queryForObject(
                "SELECT id FROM places WHERE external_id=?", Long.class, id))).toList();
        return requests.createRequestWithNotes(921L, new CreateRequest("T0921", null, "테스트", items));
    }

    private AiSummaryJob completed(String slug) {
        await().atMost(10, TimeUnit.SECONDS).until(() -> jobs.findByRequestSlug(slug)
                .map(job -> switch (job.getStatus()) {
                    case PENDING, RUNNING -> false;
                    default -> true;
                }).orElse(false));
        return jobs.findByRequestSlug(slug).orElseThrow();
    }

    private int summaryCount(String slug) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM place_summaries s JOIN request_place_aggregates a
                ON s.place_id=a.place_id WHERE a.request_id=?
                """, Integer.class, slug);
    }

    private MockResponse response(String text) throws IOException {
        String json = mapper.writeValueAsString(Map.of("summary_text", text));
        String body = mapper.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", json)))));
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }
}
