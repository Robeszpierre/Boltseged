package hu.boltseged.billing;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface CustomerInvoiceDhlLineRepository extends JpaRepository<CustomerInvoiceDhlLine, CustomerInvoiceDhlLine.Key> {
    @EntityGraph(attributePaths = {"invoice", "line", "line.charges", "shipment"})
    List<CustomerInvoiceDhlLine> findByShipmentIdIn(Collection<UUID> shipmentIds);
    @EntityGraph(attributePaths = {"invoice", "line", "shipment"})
    List<CustomerInvoiceDhlLine> findByInvoiceId(UUID invoiceId);
}
