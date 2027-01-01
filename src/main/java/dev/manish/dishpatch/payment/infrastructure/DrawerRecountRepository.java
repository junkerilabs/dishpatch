package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.DrawerRecount;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The counts of drawers that were opened again, in the current tenant. They are never changed. */
public interface DrawerRecountRepository extends Repository<DrawerRecount, UUID> {

  /**
   * Keeps a count.
   *
   * @param recount the count
   * @return the saved count
   */
  DrawerRecount save(DrawerRecount recount);

  /**
   * The earlier counts of a session.
   *
   * @param drawerSessionId the session
   * @return the counts, oldest first
   */
  @BoundedResult("one row each time a manager opens one drawer again")
  List<DrawerRecount> findByDrawerSessionIdOrderByReopenedAtAscIdAsc(UUID drawerSessionId);
}
