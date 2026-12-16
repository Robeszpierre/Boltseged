package hu.boltseged.billing.reconciliation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dhl_invoice_import_jobs")
public class DhlInvoiceImportJob {
    @Id private UUID id;
    private String status;
    private UUID submittedBy;
    private Instant submittedAt;
    private Instant startedAt;
    private Instant completedAt;
    private int processedFiles;
    private int newInvoices;
    private int duplicateInvoices;
    private int importedLines;
    private int matchedLines;
    private int unmatchedLines;
    private int conflictingInvoices;
    private int failedFiles;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String totalsByCurrency;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String fileResults;

    protected DhlInvoiceImportJob() {}
    public DhlInvoiceImportJob(UUID submittedBy) {
        id = UUID.randomUUID(); status = "QUEUED"; this.submittedBy = submittedBy;
        submittedAt = Instant.now(); totalsByCurrency = "{}"; fileResults = "[]";
    }
    public void running() { status = "RUNNING"; startedAt = Instant.now(); }
    public void complete(DhlInvoiceImportService.JobSummary value, String totals, String results) {
        status = "COMPLETED"; completedAt = Instant.now(); copy(value); totalsByCurrency = totals; fileResults = results;
    }
    public void progress(DhlInvoiceImportService.JobSummary value, String totals, String results) {
        copy(value); totalsByCurrency = totals; fileResults = results;
    }
    public void failed(DhlInvoiceImportService.JobSummary value, String totals, String results) {
        status = "FAILED"; completedAt = Instant.now(); copy(value); totalsByCurrency = totals; fileResults = results;
    }
    public void interrupted(String results) {
        status = "FAILED";
        completedAt = Instant.now();
        failedFiles = Math.max(failedFiles, 1);
        fileResults = results;
    }
    private void copy(DhlInvoiceImportService.JobSummary value) {
        processedFiles = value.processedFiles(); newInvoices = value.newInvoices();
        duplicateInvoices = value.duplicateInvoices(); importedLines = value.importedLines();
        matchedLines = value.matchedLines(); unmatchedLines = value.unmatchedLines();
        conflictingInvoices = value.conflictingInvoices(); failedFiles = value.failedFiles();
    }
    public UUID getId() { return id; }
    public String getStatus() { return status; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public int getProcessedFiles() { return processedFiles; }
    public int getNewInvoices() { return newInvoices; }
    public int getDuplicateInvoices() { return duplicateInvoices; }
    public int getImportedLines() { return importedLines; }
    public int getMatchedLines() { return matchedLines; }
    public int getUnmatchedLines() { return unmatchedLines; }
    public int getConflictingInvoices() { return conflictingInvoices; }
    public int getFailedFiles() { return failedFiles; }
    public String getTotalsByCurrency() { return totalsByCurrency; }
    public String getFileResults() { return fileResults; }
}
