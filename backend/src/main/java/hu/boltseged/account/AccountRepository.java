package hu.boltseged.account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;
public interface AccountRepository extends JpaRepository<Account, UUID> {
  Optional<Account> findByEmailIgnoreCase(String email);
  @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select a from Account a where a.id=:id")
  Optional<Account> findByIdForBillingUpdate(@Param("id") UUID id);
  @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select a from Account a where a.id in :ids")
  List<Account> findAllByIdForBillingUpdate(@Param("ids") Collection<UUID> ids);
}
