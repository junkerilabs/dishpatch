package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps a location to its number of catering orders a day (KAN-304). The orders themselves are
 * counted, under a lock on the location's catering settings, so orders placed at the same moment
 * wait for each other in the database, and a cancelled order gives its place back by itself.
 */
@Service
class CateringDays {

  private final LocationOrdering locations;
  private final OrderRepository orders;

  /**
   * Creates the service.
   *
   * @param locations the locations' daily limits
   * @param orders counts the orders
   */
  CateringDays(LocationOrdering locations, OrderRepository orders) {
    this.locations = locations;
    this.orders = orders;
  }

  /**
   * Makes sure a date has a place left for the order this transaction writes next. No other order
   * can take it until the transaction ends.
   *
   * @param locationId the location
   * @param date the date
   * @throws DomainException with {@link OrderErrorCode#CATERING_DAY_FULL} when it has none
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void requirePlace(UUID locationId, LocalDate date) {
    Optional<Integer> limit = locations.lockCateringOrdersPerDay(locationId);
    if (limit.isPresent()
        && orders.countByLocationIdAndCateringDateAndStatusNot(
                locationId, date, OrderStatus.CANCELLED)
            >= limit.get()) {
      throw new DomainException(
          OrderErrorCode.CATERING_DAY_FULL,
          "The location takes no more catering orders for %s".formatted(date));
    }
  }
}
