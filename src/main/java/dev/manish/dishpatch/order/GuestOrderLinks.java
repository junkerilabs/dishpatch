package dev.manish.dishpatch.order;

import java.util.Optional;
import java.util.UUID;

/**
 * Issues the link a guest opens their order with (KAN-208), for the emails that tell them about it.
 */
public interface GuestOrderLinks {

  /**
   * A new link token for a guest's order. Only its hash is kept, and the order's earlier links keep
   * working until the order's links run out.
   *
   * @param orderId the guest's order, in the bound tenant
   * @return the token to put in the link
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND} when there is no such order
   * @throws IllegalStateException when a signed-in customer placed the order
   */
  String issueLink(UUID orderId);

  /**
   * The guest's order a link opens, while the link still works, so the guest can pay for it by card
   * (KAN-229).
   *
   * @param token the token from the link
   * @return the order, or empty when no guest order has that link or the link has run out
   */
  Optional<UUID> orderFor(String token);
}
