package hu.boltseged.billing;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.*;

public interface CustomerBillingBreakdownRepository extends JpaRepository<CustomerBillingBreakdown, UUID> {
    @EntityGraph(attributePaths = {"shipment", "snapshot"}) Optional<CustomerBillingBreakdown> findByShipmentId(UUID shipmentId);
    @EntityGraph(attributePaths = {"shipment", "snapshot"}) List<CustomerBillingBreakdown> findByShipmentIdIn(Collection<UUID> shipmentIds);
}
