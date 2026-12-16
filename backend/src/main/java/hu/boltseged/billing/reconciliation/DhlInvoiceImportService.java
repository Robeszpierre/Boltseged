package hu.boltseged.billing.reconciliation;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class DhlInvoiceImportService {
    private final DhlInvoiceImportJobRepository jobs;
    private final DhlInvoiceImportProperties properties;
    private final DhlInvoiceImportWorker worker;

    public DhlInvoiceImportService(DhlInvoiceImportJobRepository jobs, DhlInvoiceImportProperties properties,
                                   DhlInvoiceImportWorker worker) {
        this.jobs = jobs; this.properties = properties; this.worker = worker;
    }

    public DhlInvoiceImportJob submit(List<MultipartFile> files, UUID adminId) {
        if (files == null || files.isEmpty()) throw new IllegalArgumentException("Válassz legalább egy DHL CSV vagy ZIP fájlt.");
        if (files.size() > properties.getMaxUploadFiles()) throw new IllegalArgumentException("Túl sok fájlt választottál ki egyszerre.");
        DhlInvoiceImportJob job = jobs.save(new DhlInvoiceImportJob(adminId));
        Path directory = properties.getStagingPath().toAbsolutePath().normalize().resolve(job.getId().toString()).normalize();
        if (!directory.startsWith(properties.getStagingPath().toAbsolutePath().normalize()))
            throw new IllegalStateException("Érvénytelen import könyvtár.");
        List<Path> staged = new ArrayList<>();
        try {
            Files.createDirectories(directory);
            for (int index = 0; index < files.size(); index++) {
                MultipartFile file = files.get(index);
                String original = safeFilename(file.getOriginalFilename(), index);
                String lower = original.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".csv") && !lower.endsWith(".zip"))
                    throw new IllegalArgumentException("Nem támogatott fájltípus: " + original);
                if (file.isEmpty() || file.getSize() > properties.getMaxFileBytes())
                    throw new IllegalArgumentException("A fájl üres vagy túl nagy: " + original);
                Path target = directory.resolve(index + "-" + original).normalize();
                if (!target.startsWith(directory)) throw new IllegalArgumentException("Érvénytelen fájlnév.");
                try (var input = file.getInputStream()) { Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING); }
                staged.add(target);
            }
        } catch (IOException | RuntimeException ex) {
            cleanup(directory);
            jobs.delete(job);
            throw ex instanceof RuntimeException runtime ? runtime : new IllegalStateException("A feltöltés nem menthető.", ex);
        }
        worker.process(job.getId(), directory, staged, adminId);
        return job;
    }

    private static String safeFilename(String value, int index) {
        String file = value == null ? "invoice-" + index + ".csv" : Path.of(value).getFileName().toString();
        return file.replaceAll("[^A-Za-z0-9._ -]", "_");
    }
    static void cleanup(Path directory) {
        if (directory == null || !Files.exists(directory)) return;
        try (var paths = Files.walk(directory)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }

    public record JobSummary(int processedFiles, int newInvoices, int duplicateInvoices, int importedLines,
                             int matchedLines, int unmatchedLines, int conflictingInvoices, int failedFiles) {
        JobSummary add(DhlInvoiceFileImporter.FileResult result) {
            return new JobSummary(processedFiles + 1, newInvoices + ("IMPORTED".equals(result.status()) ? 1 : 0),
                    duplicateInvoices + ("DUPLICATE".equals(result.status()) ? 1 : 0),
                    importedLines + result.importedLines(), matchedLines + result.matchedLines(),
                    unmatchedLines + result.unmatchedLines(),
                    conflictingInvoices + ("CONFLICT".equals(result.status()) ? 1 : 0),
                    failedFiles + ("FAILED".equals(result.status()) ? 1 : 0));
        }
        static JobSummary empty() { return new JobSummary(0,0,0,0,0,0,0,0); }
    }
}
