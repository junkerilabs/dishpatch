package dev.manish.dishpatch.identity;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.UUID;

/**
 * The codes that pair a till or a kitchen screen (KAN-386), as the platform tells a new device
 * which restaurant to name. Identity owns the codes and implements this.
 */
public interface DevicePairingCodes {

  /**
   * The restaurant whose manager made a code. The code stays usable, so the device can pair with
   * it.
   *
   * @param typed the code as typed, with or without its dash, in any case
   * @return the restaurant's tenant
   * @throws DomainException with {@code INVALID_PAIRING_CODE} when the code is unknown, used or too
   *     old
   */
  UUID restaurantOf(String typed);
}
