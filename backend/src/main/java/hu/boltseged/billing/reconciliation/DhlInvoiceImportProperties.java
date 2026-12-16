package hu.boltseged.billing.reconciliation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

@Component
@ConfigurationProperties(prefix = "app.dhl-invoice-import")
public class DhlInvoiceImportProperties {
    private Path stagingPath = Path.of(System.getProperty("java.io.tmpdir"), "boltseged-dhl-imports");
    private int maxUploadFiles = 50;
    private long maxFileBytes = 31_457_280;
    private int maxZipEntries = 500;
    private long maxTotalUncompressedBytes = 262_144_000;
    public Path getStagingPath() { return stagingPath; }
    public void setStagingPath(Path value) { stagingPath = value; }
    public int getMaxUploadFiles() { return maxUploadFiles; }
    public void setMaxUploadFiles(int value) { maxUploadFiles = value; }
    public long getMaxFileBytes() { return maxFileBytes; }
    public void setMaxFileBytes(long value) { maxFileBytes = value; }
    public int getMaxZipEntries() { return maxZipEntries; }
    public void setMaxZipEntries(int value) { maxZipEntries = value; }
    public long getMaxTotalUncompressedBytes() { return maxTotalUncompressedBytes; }
    public void setMaxTotalUncompressedBytes(long value) { maxTotalUncompressedBytes = value; }
}
