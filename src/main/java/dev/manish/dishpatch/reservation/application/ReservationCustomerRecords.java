package dev.manish.dishpatch.reservation.application;

import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.infrastructure.CustomerReservationRows;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A customer's bookings in their account's export and deletion (KAN-69). */
@Service
class ReservationCustomerRecords implements CustomerRecords {

  private final CustomerReservationRows rows;
  private final Clock clock;

  ReservationCustomerRecords(CustomerReservationRows rows, Clock clock) {
    this.rows = rows;
    this.clock = clock;
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of("reservations", rows.list(customer));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    if (rows.hasComing(customer, clock.instant())) {
      throw new DomainException(
          ReservationErrorCode.CUSTOMER_HAS_COMING_RESERVATION,
          "A table is still booked. Cancel the booking before deleting the account.");
    }
    rows.erase(customer);
  }
}
