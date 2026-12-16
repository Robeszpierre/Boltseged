package hu.boltseged.billing.reconciliation;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Component
public class DhlInvoiceImportRecovery implements ApplicationRunner {
    private static final String INTERRUPTED_RESULT =
            "[{\"filename\":\"import\",\"status\":\"FAILED\",\"error\":\"Az importálás a backend újraindítása miatt megszakadt. Töltsd fel újra a fájlokat.\"}]";

    private final DhlInvoiceImportJobRepository jobs;
    private final DhlInvoiceImportProperties properties;

    public DhlInvoiceImportRecovery(DhlInvoiceImportJobRepository jobs, DhlInvoiceImportProperties properties) {
        this.jobs = jobs;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments arguments) {
        List<DhlInvoiceImportJob> interrupted = jobs.findAllByStatusIn(List.of("QUEUED", "RUNNING"));
        interrupted.forEach(job -> job.interrupted(INTERRUPTED_RESULT));
        jobs.saveAll(interrupted);
        cleanupStagingDirectories();
    }

    private void cleanupStagingDirectories() {
        Path staging = properties.getStagingPath().toAbsolutePath().normalize();
        if (!Files.isDirectory(staging)) return;
        try (var children = Files.list(staging)) {
            children.filter(Files::isDirectory).forEach(DhlInvoiceImportService::cleanup);
        } catch (IOException ignored) {
            // A stale staging directory is retried at the next startup; job state is already recoverable.
        }
    }
}
