package io.github.ssforu.pin4u.features.requests.application;

import io.github.ssforu.pin4u.features.requests.application.AiSummaryService.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Component
@RequiredArgsConstructor
public class AiSummaryWorker {
    private final JdbcTemplate jdbc;
    private final AiSummaryService service;

    // 요청 저장과 같은 트랜잭션을 사용한다. 롤백된 요청의 작업은 남지 않는다.
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String slug) {
        jdbc.update("""
                INSERT INTO ai_summary_job (request_slug) VALUES (?)
                ON CONFLICT (request_slug) DO NOTHING
                """, slug);
    }

    // 비동기 풀이 포화되어 호출 스레드에서 실행되더라도 이전 트랜잭션을 사용하지 않는다.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void execute(String slug, boolean recovery) {
        var attempts = jdbc.queryForList("""
                UPDATE ai_summary_job
                   SET status='RUNNING', attempts=attempts+1, updated_at=now(), last_error=NULL
                 WHERE request_slug=? AND attempts < 3
                   AND (status='PENDING' OR (? AND
                       (status='FAILED' OR (status='RUNNING' AND updated_at < now() - interval '30 minutes'))))
                RETURNING attempts
                """, Integer.class, slug, recovery);
        if (attempts.isEmpty()) return;

        Result result;
        String error = null;
        try {
            result = service.generateAndSaveSummary(slug, attempts.get(0));
            if (result == Result.FAILED) error = "SUMMARY_UNAVAILABLE";
        } catch (Exception e) {
            log.warn("Summary job failed ({})", e.getClass().getSimpleName());
            result = Result.FAILED;
            error = "SUMMARY_PROCESSING_FAILED";
        }

        // 오래 걸린 이전 시도가 복구 작업의 결과를 덮어쓰지 않도록 선점 번호를 확인한다.
        jdbc.update("""
                UPDATE ai_summary_job SET status=?, updated_at=now(), last_error=?
                 WHERE request_slug=? AND status='RUNNING' AND attempts=?
                """, result.name(), error, slug, attempts.get(0));
    }
}
