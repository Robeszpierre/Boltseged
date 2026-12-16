package hu.boltseged.billing;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.*;

public interface CustomerInvoiceShipmentRepository extends JpaRepository<CustomerInvoiceShipment, CustomerInvoiceShipment.Key> {
    boolean existsByShipmentId(UUID shipmentId);
    @EntityGraph(attributePaths = {"invoice", "invoice.account", "shipment", "breakdown", "billingSnapshot"})
    List<CustomerInvoiceShipment> findAllByShipmentId(UUID shipmentId);
    @EntityGraph(attributePaths = {"invoice", "shipment", "breakdown", "billingSnapshot"})
    List<CustomerInvoiceShipment> findByShipmentIdIn(Collection<UUID> shipmentIds);
}
