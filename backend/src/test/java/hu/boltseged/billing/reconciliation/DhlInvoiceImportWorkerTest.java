package hu.boltseged.billing.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DhlInvoiceImportWorkerTest {
    @TempDir Path temp;

    @Test
    void zipProcessesCsvEntriesIndependentlyAndIgnoresOtherFiles() throws Exception {
        DhlInvoiceImportJobRepository jobs = mock(DhlInvoiceImportJobRepository.class);
        DhlInvoiceFileImporter importer = mock(DhlInvoiceFileImporter.class);
        DhlInvoiceImportProperties properties = new DhlInvoiceImportProperties();
        properties.setMaxFileBytes(1024 * 1024); properties.setMaxZipEntries(10); properties.setMaxTotalUncompressedBytes(2 * 1024 * 1024);
        DhlInvoiceImportJob job = new DhlInvoiceImportJob(UUID.randomUUID());
        when(jobs.findById(job.getId())).thenReturn(Optional.of(job));
        when(jobs.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(importer.importCsv(anyString(),any(),any())).thenAnswer(invocation ->
                DhlInvoiceFileImporter.FileResult.imported(invocation.getArgument(0),"INV",1,1,0, Map.of("HUF",java.math.BigDecimal.TEN)));
        Path zip = temp.resolve("invoices.zip"); Files.write(zip, archive());
        DhlInvoiceImportWorker worker = new DhlInvoiceImportWorker(jobs,importer,properties,new ObjectMapper());

        worker.process(job.getId(),temp,List.of(zip),UUID.randomUUID());

        verify(importer,times(2)).importCsv(anyString(),any(),any());
        verify(jobs,atLeast(4)).save(job);
        assertEquals("COMPLETED",job.getStatus());
        assertEquals(2,job.getProcessedFiles());
        assertEquals(2,job.getNewInvoices());
    }

    @Test
    void malformedCsvIsReportedAndStagingIsCleaned() throws Exception {
        DhlInvoiceImportJobRepository jobs = mock(DhlInvoiceImportJobRepository.class);
        DhlInvoiceFileImporter importer = mock(DhlInvoiceFileImporter.class);
        DhlInvoiceImportProperties properties = new DhlInvoiceImportProperties();
        properties.setMaxFileBytes(1024);
        DhlInvoiceImportJob job = new DhlInvoiceImportJob(UUID.randomUUID());
        when(jobs.findById(job.getId())).thenReturn(Optional.of(job));
        when(jobs.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(importer.importCsv(anyString(), any(), any()))
                .thenThrow(new IllegalArgumentException("Hiányzó kötelező DHL CSV oszlop: Line Type"));
        Path csv = Files.writeString(temp.resolve("bad.csv"), "bad");

        new DhlInvoiceImportWorker(jobs, importer, properties, new ObjectMapper())
                .process(job.getId(), temp, List.of(csv), UUID.randomUUID());

        assertEquals("COMPLETED", job.getStatus());
        assertEquals(1, job.getFailedFiles());
        assertFalse(Files.exists(temp));
        org.junit.jupiter.api.Assertions.assertTrue(job.getFileResults().contains("Hiányzó kötelező"));
    }
    private static byte[] archive() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String name : List.of("a.csv","folder/b.csv","readme.txt")) {
                zip.putNextEntry(new ZipEntry(name)); zip.write("data".getBytes()); zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
