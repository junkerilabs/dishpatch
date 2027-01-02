package dev.manish.dishpatch.identity;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.UUID;

/**
 * Who may know what people earn (KAN-513): the owners, and a manager whom an owner allows it. It is
 * read from the accounts each time, never from a token, so it ends at once.
 */
public interface PayAccess {

  /**
   * Whether somebody sees what people earn at the locations where they may read hours.
   *
   * @param userId the person
   * @return true for an active owner, and for an active manager whom an owner allows it
   */
  boolean seesPay(UUID userId);

  /**
   * Whether somebody who sees what people earn may also change what one of them does.
   *
   * @param callerId somebody who {@link #seesPay sees pay}
   * @param personId whose pay it is
   * @return true for an owner, and for a manager when the person is staff and works only at the
   *     manager's locations, so never for their own
   * @throws DomainException with {@code NOT_FOUND} when the person is none of the team that the
   *     caller may see
   */
  boolean changesPayOf(UUID callerId, UUID personId);
}
