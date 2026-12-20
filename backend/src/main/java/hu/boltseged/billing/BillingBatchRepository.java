package hu.boltseged.billing;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.*;

public interface BillingBatchRepository extends JpaRepository<BillingBatch, UUID> {
    boolean existsByStatusIn(Collection<String> statuses);
    List<BillingBatch> findByStatusIn(Collection<String> statuses);
    @EntityGraph(attributePaths = {"items", "items.account"})
    Optional<BillingBatch> findTopByOrderByCreatedAtDesc();
    @EntityGraph(attributePaths = {"items", "items.account"})
    Optional<BillingBatch> findDetailedById(UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BillingBatch b where b.id=:id")
    Optional<BillingBatch> findByIdForUpdate(@Param("id") UUID id);
}
