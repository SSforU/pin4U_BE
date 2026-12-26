package io.github.ssforu.pin4u.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ssforu.pin4u.TestcontainersConfiguration;
import io.github.ssforu.pin4u.common.auth.AuthTokenProvider;
import io.github.ssforu.pin4u.common.exception.GlobalExceptionHandler;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.reactive.function.client.WebClientResponseException;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ApiBoundaryTest {
    @Autowired MockMvc mvc;
    @Autowired AuthTokenProvider tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired GlobalExceptionHandler errors;
    private RecommendationFixture fixture;
    private Cookie owner;
    private Cookie other;

    @BeforeEach
    void seed() {
        fixture = RecommendationFixture.create(jdbc);
        jdbc.execute("""
                INSERT INTO users(id,nickname,preference_text,created_at,updated_at)
                VALUES (922,'두번째','테스트',now(),now()) ON CONFLICT (id) DO NOTHING
                """);
        owner = new Cookie("uid", tokens.issueToken(921L));
        other = new Cookie("uid", tokens.issueToken(922L));
    }

    @Test
    void personalListsAndLegacyProfilesAreScopedToSignedUser() throws Exception {
        mvc.perform(get("/api/requests")).andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get("/api/requests").cookie(other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/api/requests").cookie(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].slug").value(org.hamcrest.Matchers.hasItem(fixture.slug())));
        mvc.perform(delete("/api/requests/{slug}", fixture.slug()).cookie(other)).andExpect(status().isForbidden());
        mvc.perform(get("/api/requests/{slug}", fixture.slug())).andExpect(status().isOk());
        for (String path : new String[]{"/api/user", "/api/user/1"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).cookie(other)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.user.id").value(922))
                    .andExpect(header().string("Referrer-Policy", "no-referrer"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        }
    }

    @Test
    void validationStopsBeforeWriting() throws Exception {
        var url = "/api/requests/" + fixture.slug() + "/recommendations";
        var body = Map.of("items", Collections.nCopies(51, Map.of("external_id", fixture.first())));
        mvc.perform(post(url).cookie(owner).contentType("application/json").content(mapper.writeValueAsBytes(body)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        mvc.perform(post(url).cookie(owner).contentType("application/json").content(" ".repeat(262145)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(post(url).cookie(owner).contentType("application/json").content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.message").value("invalid request format"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM request_place_aggregates WHERE request_id=?",
                Integer.class, fixture.slug())).isZero();
    }

    @Test
    void credentialedBrowserRequestsRequireExplicitOrigin() throws Exception {
        mvc.perform(get("/api/me").cookie(owner).header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        mvc.perform(get("/api/me").cookie(owner).header("Origin", "https://preview.example.test"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void externalErrorsDoNotEchoProviderDetails() throws Exception {
        var upstream = WebClientResponseException.create(503, "test-only-detail", HttpHeaders.EMPTY,
                "private-response".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        var response = errors.handleWebClient(upstream, new MockHttpServletRequest());
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(mapper.writeValueAsString(response.getBody())).contains("UPSTREAM_ERROR")
                .doesNotContain("test-only-detail", "private-response");
    }
}
