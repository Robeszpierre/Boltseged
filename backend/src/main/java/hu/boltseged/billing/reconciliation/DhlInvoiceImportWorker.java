package hu.boltseged.billing.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class DhlInvoiceImportWorker {
    private final DhlInvoiceImportJobRepository jobs;
    private final DhlInvoiceFileImporter importer;
    private final DhlInvoiceImportProperties properties;
    private final ObjectMapper json;

    public DhlInvoiceImportWorker(DhlInvoiceImportJobRepository jobs, DhlInvoiceFileImporter importer,
                                  DhlInvoiceImportProperties properties, ObjectMapper json) {
        this.jobs = jobs; this.importer = importer; this.properties = properties; this.json = json;
    }

    @Async
    public void process(UUID jobId, Path directory, List<Path> staged, UUID adminId) {
        DhlInvoiceImportJob job = jobs.findById(jobId).orElseThrow();
        job.running(); jobs.save(job);
        List<DhlInvoiceFileImporter.FileResult> results = new ArrayList<>();
        Map<String, BigDecimal> totals = new TreeMap<>();
        try {
            for (Path path : staged) {
                if (path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) processZip(path, adminId, job, results, totals);
                else processCsv(path.getFileName().toString(), readBounded(Files.newInputStream(path), properties.getMaxFileBytes()), adminId, job, results, totals);
            }
            DhlInvoiceImportService.JobSummary summary = summarize(results);
            job.complete(summary, json.writeValueAsString(totals), json.writeValueAsString(results));
        } catch (Exception ex) {
            results.add(DhlInvoiceFileImporter.FileResult.failed("import", safeMessage(ex)));
            DhlInvoiceImportService.JobSummary summary = summarize(results);
            try { job.failed(summary, json.writeValueAsString(totals), json.writeValueAsString(results)); }
            catch (Exception ignored) { job.failed(summary, "{}", "[]"); }
        } finally {
            jobs.save(job);
            DhlInvoiceImportService.cleanup(directory);
        }
    }

    private void processZip(Path path, UUID adminId, DhlInvoiceImportJob job,
                            List<DhlInvoiceFileImporter.FileResult> results,
                            Map<String, BigDecimal> totals) throws IOException {
        int entries = 0;
        long expanded = 0;
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(path))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                if (++entries > properties.getMaxZipEntries()) throw new IllegalArgumentException("A ZIP túl sok fájlt tartalmaz.");
                String name = Path.of(entry.getName()).getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".zip")) {
                    results.add(DhlInvoiceFileImporter.FileResult.failed(name, "Beágyazott ZIP nem támogatott."));
                    updateProgress(job, results, totals);
                    continue;
                }
                if (!lower.endsWith(".csv")) continue;
                byte[] bytes = readBounded(zip, properties.getMaxFileBytes());
                expanded += bytes.length;
                if (expanded > properties.getMaxTotalUncompressedBytes()) throw new IllegalArgumentException("A ZIP kicsomagolt mérete túl nagy.");
                processCsv(path.getFileName() + "/" + name, bytes, adminId, job, results, totals);
            }
        }
    }

    private void processCsv(String name, byte[] bytes, UUID adminId, DhlInvoiceImportJob job,
                            List<DhlInvoiceFileImporter.FileResult> results, Map<String, BigDecimal> totals) {
        try {
            DhlInvoiceFileImporter.FileResult result = importer.importCsv(name, bytes, adminId);
            results.add(result);
            result.totals().forEach((currency, amount) -> totals.merge(currency, amount, BigDecimal::add));
        } catch (Exception ex) {
            results.add(DhlInvoiceFileImporter.FileResult.failed(name, safeMessage(ex)));
        }
        updateProgress(job, results, totals);
    }

    private void updateProgress(DhlInvoiceImportJob job, List<DhlInvoiceFileImporter.FileResult> results,
                                Map<String, BigDecimal> totals) {
        try {
            job.progress(summarize(results), json.writeValueAsString(totals), json.writeValueAsString(results));
            jobs.save(job);
        } catch (Exception ex) {
            throw new IllegalStateException("Az importálási állapot nem menthető.", ex);
        }
    }

    private static byte[] readBounded(InputStream input, long maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            total += read;
            if (total > maximum) throw new IllegalArgumentException("A CSV fájl túl nagy.");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
    private static DhlInvoiceImportService.JobSummary summarize(List<DhlInvoiceFileImporter.FileResult> results) {
        DhlInvoiceImportService.JobSummary summary = DhlInvoiceImportService.JobSummary.empty();
        for (var result : results) summary = summary.add(result);
        return summary;
    }
    private static String safeMessage(Exception ex) {
        if (ex instanceof IllegalArgumentException) {
            String message = ex.getMessage();
            if (message != null && !message.isBlank()) return message;
        }
        return "A fájl feldolgozása belső hiba miatt sikertelen. Ellenőrizd a fájlt, vagy próbáld újra később.";
    }
}
