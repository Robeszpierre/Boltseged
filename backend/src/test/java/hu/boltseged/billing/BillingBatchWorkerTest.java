package hu.boltseged.billing;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.mockito.Mockito.*;

class BillingBatchWorkerTest {
    @Test
    void isolatedInvoiceFailureDoesNotStopRemainingCustomerInvoices() {
        BillingBatchService service = mock(BillingBatchService.class);
        BillingBatchRepository repository = mock(BillingBatchRepository.class);
        UUID batch = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        when(service.begin(batch)).thenReturn(List.of(first, second));
        RuntimeException failure = new RuntimeException("provider failure");
        doThrow(failure).when(service).processItem(first);

        new BillingBatchWorker(service, repository, null).start(batch);

        verify(service).failUnexpected(first, failure);
        verify(service).processItem(second);
        verify(service).finish(batch);
    }
}
