package hu.boltseged.billing.reconciliation;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;
import java.util.Collection;
import java.util.List;

public interface DhlInvoiceImportJobRepository extends JpaRepository<DhlInvoiceImportJob, UUID> {
    List<DhlInvoiceImportJob> findAllByStatusIn(Collection<String> statuses);
}
