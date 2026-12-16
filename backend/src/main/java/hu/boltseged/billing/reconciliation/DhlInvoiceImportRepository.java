package hu.boltseged.billing.reconciliation;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface DhlInvoiceImportRepository extends JpaRepository<DhlInvoiceImport, UUID> {
    Optional<DhlInvoiceImport> findByFileSha256(String fileSha256);
    Optional<DhlInvoiceImport> findByInvoiceIdentifier(String invoiceIdentifier);

    @Query("select i from DhlInvoiceImport i where (cast(:invoicePattern as string) is null or lower(i.invoiceNumber) like :invoicePattern) and (cast(:type as string) is null or i.invoiceType=:type) and (cast(:from as date) is null or i.invoiceDate>=:from) and (cast(:to as date) is null or i.invoiceDate<=:to) and (cast(:shipment as string) is null or exists(select l.id from DhlInvoiceShipmentLine l where l.invoiceImport=i and l.shipmentNumber=:shipment)) and (cast(:matching as string) is null or exists(select l.id from DhlInvoiceShipmentLine l where l.invoiceImport=i and l.matchingStatus=:matching)) order by i.invoiceDate desc nulls last, i.importedAt desc")
    Page<DhlInvoiceImport> search(@Param("invoicePattern") String invoicePattern, @Param("type") String type,
                                  @Param("shipment") String shipment, @Param("matching") String matching,
                                  @Param("from") java.time.LocalDate from, @Param("to") java.time.LocalDate to,
                                  Pageable pageable);
}
