package io.github.ssforu.pin4u.features.requests.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiSummaryServiceImpl implements AiSummaryService {

    private final SummaryClient client;
    private final AiSummaryTxHelper txHelper;

    @Value("${app.ai.enabled:true}")
    private boolean aiEnabled;

    @Override
    public Result generateAndSaveSummary(String requestSlug, int attempt) {
        if (!aiEnabled) return Result.SKIPPED;
        var targets = txHelper.loadTargets(requestSlug);
        if (targets.isEmpty()) return Result.SKIPPED;

        // 외부 호출 중에는 DB 연결을 점유하지 않는다. 재실행 시 이미 저장한 장소는 제외된다.
        boolean failed = false;
        for (var target : targets) {
            var summary = generateSummary(target.placeName(), target.categoryName(), null, null, null, null);
            if (summary.isEmpty()) {
                failed = true;
                continue;
            }
            if (!txHelper.saveSummary(requestSlug, attempt, target.placeId(), summary.get())) {
                // 이미 다른 실행으로 넘어간 작업은 다음 장소를 호출하지 않는다.
                return Result.SKIPPED;
            }
        }
        return failed ? Result.FAILED : Result.SUCCEEDED;
    }

    @Override
    public Optional<String> generateSummary(
            String placeName, String categoryName,
            Double rating, Integer ratingCount,
            List<String> reviewSnippets, List<String> userTags
    ) {
        if (!aiEnabled) return Optional.empty();
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("place_name", placeName);
        evidence.put("category_name", categoryName);
        if (rating != null) evidence.put("rating", rating);
        if (ratingCount != null) evidence.put("rating_count", ratingCount);
        if (reviewSnippets != null && !reviewSnippets.isEmpty()) evidence.put("review_snippets", reviewSnippets);
        if (userTags != null && !userTags.isEmpty()) evidence.put("user_tags", userTags);
        try {
            return Optional.of(client.complete(evidence));
        } catch (Exception e) {
            log.warn("Summary unavailable ({})", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
