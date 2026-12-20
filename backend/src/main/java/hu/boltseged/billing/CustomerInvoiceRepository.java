package hu.boltseged.billing;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.*;

public interface CustomerInvoiceRepository extends JpaRepository<CustomerInvoice, UUID> {
    @EntityGraph(attributePaths = {"account", "shipments", "shipments.shipment", "shipments.breakdown"})
    Optional<CustomerInvoice> findDetailedById(UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select i from CustomerInvoice i where i.id=:id")
    Optional<CustomerInvoice> findByIdForUpdate(@Param("id") UUID id);
    @EntityGraph(attributePaths = {"account"})
    Page<CustomerInvoice> findByAccountIdOrderByCreatedAtDesc(UUID accountId, Pageable pageable);
    @EntityGraph(attributePaths = {"account"})
    Page<CustomerInvoice> findByAccountIdAndStatusOrderByCreatedAtDesc(UUID accountId, String status, Pageable pageable);
    @EntityGraph(attributePaths = {"account"})
    Page<CustomerInvoice> findAllByOrderByCreatedAtDesc(Pageable pageable);
    Optional<CustomerInvoice> findByVendorId(String vendorId);
    Optional<CustomerInvoice> findByBatchItemId(UUID batchItemId);
    List<CustomerInvoice> findByStatus(String status);
}
