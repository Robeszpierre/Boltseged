package hu.boltseged.billing;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.*;

public interface BillingBatchItemRepository extends JpaRepository<BillingBatchItem, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from BillingBatchItem i join fetch i.batch join fetch i.account where i.id=:id")
    Optional<BillingBatchItem> findByIdForUpdate(@Param("id") UUID id);
}
