package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lets a guest, who has no account, check an order they placed (KAN-208): by the order number and
 * their email, or by the link in their confirmation email. Every miss reads as not found, so the
 * answer never tells whether an order number exists.
 */
@Service
public class GuestOrders {

  /** How long after an order is placed its link keeps working. */
  static final Duration LINK_VALIDITY = Duration.ofDays(30);

  private final OrderRepository orders;
  private final OrderQueries queries;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads and updates orders
   * @param queries builds the order's detail
   * @param clock decides whether a link has run out
   */
  GuestOrders(OrderRepository orders, OrderQueries queries, Clock clock) {
    this.orders = orders;
    this.queries = queries;
    this.clock = clock;
  }

  /**
   * A new link token for a guest's order, for the email that tells them about it. Only its hash is
   * kept, and it replaces the order's earlier link.
   *
   * @param orderId the guest's order
   * @return the token to put in the link
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when there is no such order
   * @throws IllegalStateException when a signed-in customer placed the order
   */
  @Transactional
  public String issueLink(UUID orderId) {
    String token = OpaqueTokens.generate();
    if (orders.allowGuestLookup(orderId, OpaqueTokens.hash(token)) == 0) {
      throw orders.findById(orderId).isPresent()
          ? new IllegalStateException("Only a guest's order is opened by a link")
          : OrderQueries.notFound();
    }
    return token;
  }

  /**
   * A guest's order found by its number and the email the guest gave.
   *
   * @param orderNumber the order number
   * @param email the guest's email, in any letter case
   * @return the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when no guest order has
   *     that number and email
   */
  @Transactional(readOnly = true)
  public Detail byNumber(String orderNumber, String email) {
    return orders
        .findFirstByOrderNumberAndGuestEmailOrderByPlacedAtDesc(
            orderNumber.strip(), email.strip().toLowerCase(Locale.ROOT))
        .map(queries::detailOf)
        .orElseThrow(OrderQueries::notFound);
  }

  /**
   * The guest's order a link opens, while the link still works.
   *
   * @param token the token from the link
   * @return the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when no order has that link
   *     or the link has run out
   */
  @Transactional(readOnly = true)
  public Detail byLink(String token) {
    return orders
        .findByGuestLookupTokenHash(OpaqueTokens.hash(token))
        .filter(order -> order.getPlacedAt().plus(LINK_VALIDITY).isAfter(clock.instant()))
        .map(queries::detailOf)
        .orElseThrow(OrderQueries::notFound);
  }
}
