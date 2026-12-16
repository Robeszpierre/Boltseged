package hu.boltseged.billing.reconciliation;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DhlInvoiceShipmentLineRepository extends JpaRepository<DhlInvoiceShipmentLine, UUID> {
    @EntityGraph(attributePaths = {"charges", "invoiceImport"})
    List<DhlInvoiceShipmentLine> findByShipmentId(UUID shipmentId);

    @EntityGraph(attributePaths = {"charges", "invoiceImport"})
    List<DhlInvoiceShipmentLine> findByShipmentIdIn(Collection<UUID> shipmentIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @EntityGraph(attributePaths = {"charges", "invoiceImport", "shipment"})
    @Query("select l from DhlInvoiceShipmentLine l where l.shipment.id in :shipmentIds order by l.createdAt, l.id")
    List<DhlInvoiceShipmentLine> findByShipmentIdInForBilling(@Param("shipmentIds") Collection<UUID> shipmentIds);

    @EntityGraph(attributePaths = {"charges", "invoiceImport"})
    List<DhlInvoiceShipmentLine> findByInvoiceImportIdOrderByShipmentNumberAsc(UUID invoiceImportId);

    @EntityGraph(attributePaths = {"charges", "invoiceImport"})
    List<DhlInvoiceShipmentLine> findByInvoiceImportIdIn(Collection<UUID> invoiceImportIds);

    @EntityGraph(attributePaths = {"invoiceImport", "shipment"})
    @Query(value = "select l from DhlInvoiceShipmentLine l where l.matchingStatus='UNMATCHED' and " +
            "(cast(:trackingPattern as string) is null or lower(l.shipmentNumber) like :trackingPattern) and " +
            "(cast(:invoicePattern as string) is null or lower(l.invoiceImport.invoiceNumber) like :invoicePattern) " +
            "order by l.createdAt desc, l.id desc",
            countQuery = "select count(l) from DhlInvoiceShipmentLine l where l.matchingStatus='UNMATCHED' and " +
                    "(cast(:trackingPattern as string) is null or lower(l.shipmentNumber) like :trackingPattern) and " +
                    "(cast(:invoicePattern as string) is null or lower(l.invoiceImport.invoiceNumber) like :invoicePattern)")
    Page<DhlInvoiceShipmentLine> searchUnmatched(@Param("trackingPattern") String trackingPattern,
                                                 @Param("invoicePattern") String invoicePattern,
                                                 Pageable pageable);

    @EntityGraph(attributePaths = {"charges", "invoiceImport"})
    @Query("select l from DhlInvoiceShipmentLine l where l.matchingStatus in ('UNMATCHED','REVIEW_REQUIRED') order by l.createdAt desc")
    List<DhlInvoiceShipmentLine> findRematchCandidates();

    @Query("select count(l) from DhlInvoiceShipmentLine l where l.invoiceImport.id=:invoiceId and l.matchingStatus=:status")
    long countByInvoiceAndStatus(@Param("invoiceId") UUID invoiceId, @Param("status") String status);
}
