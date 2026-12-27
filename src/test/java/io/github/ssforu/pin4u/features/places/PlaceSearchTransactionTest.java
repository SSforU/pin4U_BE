package io.github.ssforu.pin4u.features.places;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

import io.github.ssforu.pin4u.TestcontainersConfiguration;
import io.github.ssforu.pin4u.features.RecommendationFixture;
import io.github.ssforu.pin4u.features.places.application.PlaceSearchService;
import io.github.ssforu.pin4u.features.places.domain.KakaoPayload.Document;
import io.github.ssforu.pin4u.features.places.domain.KakaoSearchPort;
import io.github.ssforu.pin4u.features.places.infra.PlaceRepositoryAdapterImpl;
import io.github.ssforu.pin4u.features.recommendations.application.AiKeywordService;
import io.github.ssforu.pin4u.features.recommendations.application.AutoRecommendationService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Tag("integration")
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PlaceSearchTransactionTest {
    @MockitoBean KakaoSearchPort kakao;
    @MockitoBean AiKeywordService keywords;
    @Autowired AutoRecommendationService automatic;
    @Autowired PlaceRepositoryAdapterImpl adapter;
    @Autowired PlaceSearchService search;
    @Autowired JdbcTemplate jdbc;

    @Test
    void searchIsOutsideTransactionAndUpdatesExistingPlacesWithoutChangingTheirIds() {
        RecommendationFixture.create(jdbc);
        String id = UUID.randomUUID().toString();
        when(kakao.keywordSearch(any(), any(), anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(new Document(id, invocation.getArgument(2), "CE7", "카페", "카페", null,
                    null, null, "127.0276", "37.4979", null, "0"));
        });

        assertThat(search.search("T0921", "처음", 10).items()).hasSize(1);
        Long saved = jdbc.queryForObject("SELECT id FROM places WHERE external_id=?", Long.class, "kakao:" + id);
        search.search("T0921", "변경", 10);
        assertThat(jdbc.queryForMap("SELECT id,place_name FROM places WHERE external_id=?", "kakao:" + id))
                .containsEntry("id", saved).containsEntry("place_name", "변경");
    }

    @Test
    void automatedQueriesAlsoReleaseTheDatabaseBeforeExternalCalls() {
        var data = RecommendationFixture.create(jdbc);
        when(keywords.extractTop2(anyString())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of("카페");
        });
        when(kakao.keywordSearch(any(), any(), anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of();
        });
        assertThat(automatic.recommend(data.slug(), 1, null).items()).isEmpty();
    }

    @Test
    void duplicateExternalIdsInOneBatchKeepTheLastValue() {
        String id = UUID.randomUUID().toString();
        adapter.upsertFromKakao(List.of(
                new Document(id, "처음", null, null, null, null, null, null, "127", "37", null, null),
                new Document(id, "마지막", null, null, null, null, null, null, "127", "37", null, null)));
        assertThat(jdbc.queryForObject("SELECT place_name FROM places WHERE external_id=?", String.class, "kakao:" + id))
                .isEqualTo("마지막");
    }
}
