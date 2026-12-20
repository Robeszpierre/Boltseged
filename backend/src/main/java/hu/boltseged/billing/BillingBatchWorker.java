package hu.boltseged.billing;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Lazy;

import java.util.*;

@Service
public class BillingBatchWorker {
    private final BillingBatchService service;
    private final BillingBatchRepository batches;
    private final BillingBatchWorker self;
    public BillingBatchWorker(BillingBatchService service, BillingBatchRepository batches, @Lazy BillingBatchWorker self) {
        this.service = service; this.batches = batches; this.self = self;
    }

    @Async
    public void start(UUID batchId) {
        for (UUID itemId : service.begin(batchId)) {
            try { service.processItem(itemId); }
            catch (RuntimeException error) { service.failUnexpected(itemId, error); }
        }
        service.finish(batchId);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover() { batches.findByStatusIn(List.of("QUEUED", "RUNNING")).forEach(batch -> self.start(batch.getId())); }
}
