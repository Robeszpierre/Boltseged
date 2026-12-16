package hu.boltseged.billing.reconciliation;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ShipmentBillingSnapshotRepository extends JpaRepository<ShipmentBillingSnapshot, UUID> {
    @EntityGraph(attributePaths = "shipment") Optional<ShipmentBillingSnapshot> findByShipmentId(UUID shipmentId);
    @EntityGraph(attributePaths = "shipment") List<ShipmentBillingSnapshot> findByShipmentIdIn(Collection<UUID> shipmentIds);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select s from ShipmentBillingSnapshot s where s.shipment.id in :ids")
    List<ShipmentBillingSnapshot> findByShipmentIdInForUpdate(@Param("ids") Collection<UUID> shipmentIds);
}
