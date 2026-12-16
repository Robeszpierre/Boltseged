package hu.boltseged.billing.reconciliation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DhlInvoiceImportRecoveryTest {
    @TempDir Path temp;

    @Test
    void startupFailsInterruptedJobsAndCleansTheirStagingDirectories() throws Exception {
        DhlInvoiceImportJobRepository jobs = mock(DhlInvoiceImportJobRepository.class);
        DhlInvoiceImportJob queued = new DhlInvoiceImportJob(UUID.randomUUID());
        DhlInvoiceImportJob running = new DhlInvoiceImportJob(UUID.randomUUID());
        running.running();
        when(jobs.findAllByStatusIn(List.of("QUEUED", "RUNNING"))).thenReturn(List.of(queued, running));
        DhlInvoiceImportProperties properties = new DhlInvoiceImportProperties();
        properties.setStagingPath(temp);
        Path stale = Files.createDirectories(temp.resolve("stale-job"));
        Files.writeString(stale.resolve("invoice.csv"), "stale");

        new DhlInvoiceImportRecovery(jobs, properties).run(null);

        assertEquals("FAILED", queued.getStatus());
        assertEquals("FAILED", running.getStatus());
        assertEquals(1, queued.getFailedFiles());
        assertFalse(Files.exists(stale));
        verify(jobs).saveAll(List.of(queued, running));
    }
}
