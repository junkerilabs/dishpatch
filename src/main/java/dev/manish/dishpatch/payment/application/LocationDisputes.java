package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.order.OrderReferences;
import dev.manish.dishpatch.payment.DisputeNotices;
import dev.manish.dishpatch.payment.domain.Dispute;
import dev.manish.dishpatch.payment.infrastructure.DisputeRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads a location's disputes for its staff, and one open dispute for its email (KAN-234). */
@Service
public class LocationDisputes implements DisputeNotices {

  private final DisputeRepository disputes;
  private final Locations locations;
  private final OrderReferences orders;

  /**
   * Creates the service.
   *
   * @param disputes reads disputes
   * @param locations tells an unknown location from one without disputes
   * @param orders the numbers people know orders by
   */
  LocationDisputes(DisputeRepository disputes, Locations locations, OrderReferences orders) {
    this.disputes = disputes;
    this.locations = locations;
    this.orders = orders;
  }

  /**
   * One page of a location's disputes. An archived location's stay readable.
   *
   * @param locationId the location
   * @param staff who is asking
   * @param pageable the page and order
   * @return the disputes with their orders
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a
   *     location the manager does not manage, or with {@link PlatformErrorCode#NOT_FOUND} when the
   *     restaurant has no such location
   */
  @Transactional(readOnly = true)
  public Page<LocationDispute> list(UUID locationId, StaffMember staff, Pageable pageable) {
    staff.requireWorksAt(locationId);
    Page<Dispute> page = disputes.findByLocationId(locationId, pageable);
    if (page.getTotalElements() == 0 && !locations.exists(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location.");
    }
    Map<UUID, String> numbers =
        orders.numbersOf(page.stream().map(Dispute::getOrderId).distinct().toList());
    return page.map(dispute ->
        new LocationDispute(
            DisputeView.of(dispute),
            dispute.getOrderId(),
            numbers.getOrDefault(dispute.getOrderId(), "")));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<DisputeNotice> findOpen(UUID disputeId) {
    return disputes
        .findById(disputeId)
        .filter(dispute -> dispute.getOutcome().isEmpty())
        .map(dispute ->
            new DisputeNotice(
                dispute.getLocationId(),
                orders
                    .numbersOf(List.of(dispute.getOrderId()))
                    .getOrDefault(dispute.getOrderId(), ""),
                dispute.getAmount(),
                dispute.getStatus().inquiry(),
                dispute.getEvidenceDueBy()));
  }

  /**
   * A dispute and the order it is about.
   *
   * @param dispute the dispute
   * @param orderId the order
   * @param orderNumber the number staff and the customer see
   */
  public record LocationDispute(DisputeView dispute, UUID orderId, String orderNumber) {}
}
