package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.domain.GuestOrderLink;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.GuestOrderLinkRepository;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lets a guest, who has no account, check an order they placed (KAN-208): by the order number and
 * their email, or by the link in their confirmation email. Every miss reads as not found, so the
 * answer never tells whether an order number exists.
 */
@Service
public class GuestOrders implements GuestOrderLinks {

  /** How long after an order is placed its link keeps working. */
  static final Duration LINK_VALIDITY = Duration.ofDays(30);

  private final OrderRepository orders;
  private final GuestOrderLinkRepository links;
  private final OrderQueries queries;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param links saves and finds the links to guests' orders
   * @param queries builds the order's detail
   * @param clock decides whether a link has run out
   */
  GuestOrders(
      OrderRepository orders, GuestOrderLinkRepository links, OrderQueries queries, Clock clock) {
    this.orders = orders;
    this.links = links;
    this.queries = queries;
    this.clock = clock;
  }

  @Override
  @Transactional
  public String issueLink(UUID orderId) {
    if (!orders.existsByIdAndCustomerIdIsNull(orderId)) {
      throw orders.findById(orderId).isPresent()
          ? new IllegalStateException("Only a guest's order is opened by a link")
          : OrderQueries.notFound();
    }
    // A new row, not a change to the order, so earlier links keep working and the order's
    // version, which staff send in If-Match, stays as it was.
    String token = OpaqueTokens.generate();
    links.save(GuestOrderLink.of(orderId, OpaqueTokens.hash(token)));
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
    return live(token).map(queries::detailOf).orElseThrow(OrderQueries::notFound);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<UUID> orderFor(String token) {
    return live(token).map(Order::getId);
  }

  private Optional<Order> live(String token) {
    return links
        .findByTokenHash(OpaqueTokens.hash(token))
        .flatMap(link -> orders.findById(link.getOrderId()))
        .filter(order -> order.getPlacedAt().plus(LINK_VALIDITY).isAfter(clock.instant()));
  }
}
