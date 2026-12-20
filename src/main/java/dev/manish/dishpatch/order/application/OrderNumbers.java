package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.order.infrastructure.OrderNumberSequence;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Gives out readable order numbers, unique at each location, inside the order transaction. */
@Service
public class OrderNumbers {

  private final OrderNumberSequence sequence;

  /**
   * Creates the service.
   *
   * @param sequence the per-location counters
   */
  public OrderNumbers(OrderNumberSequence sequence) {
    this.sequence = sequence;
  }

  /**
   * The next order number at a location. Must run inside the transaction that writes the order, so
   * the number and the order commit or roll back together.
   *
   * @param locationId the location
   * @param zone the location's time zone, which decides its local date
   * @param format the location's prefix and whether it resets daily
   * @param now the time the order is placed
   * @return the order number
   * @throws IllegalArgumentException if the current tenant has no such location
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public String next(UUID locationId, ZoneId zone, OrderNumberFormat format, Instant now) {
    LocalDate today = LocalDate.ofInstant(now, zone);
    long number =
        sequence
            .next(locationId, today, format.resetsDaily())
            .orElseThrow(
                () -> new IllegalArgumentException("No such location: %s".formatted(locationId)));
    return format.format(number, today);
  }
}
