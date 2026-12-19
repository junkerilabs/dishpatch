package dev.manish.dishpatch.shared.jobs;

import java.util.UUID;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;

/**
 * The ids of active tenants, read a page at a time, for jobs that run for every tenant.
 *
 * <p>Shared code depends on no module, so the platform module, which owns tenants, implements this.
 */
public interface ActiveTenantIds {

  /**
   * One page of active tenant ids in id order, starting after a keyset position.
   *
   * @param position where the previous page ended, or {@code ScrollPosition.keyset()} for the start
   * @return the page and the position to continue from
   */
  Window<UUID> page(ScrollPosition position);
}
