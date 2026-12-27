package io.github.ssforu.pin4u.features.requests.event;

import io.github.ssforu.pin4u.features.requests.application.AiSummaryWorker;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class RequestEventListener {

    private final AiSummaryWorker worker;

    @Value("${app.ai.recovery-slug:}")
    private String recoverySlug;

    @Value("${app.ai.enabled:true}")
    private boolean aiEnabled;

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void enqueue(RequestCreatedEvent event) {
        worker.enqueue(event.requestSlug());
    }

    @Async("aiTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleRequestCreated(RequestCreatedEvent event) {
        worker.execute(event.requestSlug(), false);
    }

    // 운영자가 명시한 한 건만 재시도한다. 재시작 시 과거 요청 전체가 과금되는 것을 막는다.
    @Async("aiTaskExecutor")
    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        if (aiEnabled && !recoverySlug.isBlank()) worker.execute(recoverySlug, true);
    }
}
