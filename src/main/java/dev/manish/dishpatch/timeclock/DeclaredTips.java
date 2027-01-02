package dev.manish.dishpatch.timeclock;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** The cash tips that people declared when they clocked out (KAN-509). */
public interface DeclaredTips {

  /**
   * What people declared for the shifts that began in some time.
   *
   * @param locationId the location
   * @param from from here
   * @param to and before here
   * @return the amount of each person who said one, zero too, in the location's currency
   */
  Map<UUID, BigDecimal> of(UUID locationId, Instant from, Instant to);
}
