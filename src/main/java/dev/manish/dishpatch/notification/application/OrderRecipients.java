package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Who an order's emails go to: the guest at the address on the order, with a link to it, or the
 * signed-in customer at their account's address while the account is on.
 */
@Component
class OrderRecipients {

  private final CustomerContacts customers;
  private final GuestOrderLinks guestLinks;
  private final OrderEmailProperties properties;
  private final StorefrontLinks links;

  /**
   * Creates the lookup.
   *
   * @param customers reads a signed-in customer's address
   * @param guestLinks issues a guest's link to their order
   * @param properties the guest order page
   * @param links points the guest's link at the restaurant's own domain (KAN-297)
   */
  OrderRecipients(
      CustomerContacts customers,
      GuestOrderLinks guestLinks,
      OrderEmailProperties properties,
      StorefrontLinks links) {
    this.customers = customers;
    this.guestLinks = guestLinks;
    this.properties = properties;
    this.links = links;
  }

  /**
   * The person to write to about an order. A guest's link is issued afresh, replacing the one
   * before.
   *
   * @param order the order
   * @return the recipient, or empty when the customer cannot be reached
   */
  Optional<Recipient> of(OrderView order) {
    if (order.guest().isPresent()) {
      // Someone at the counter need not leave an address (KAN-367).
      Optional<String> email = order.guest().flatMap(OrderView.Guest::email);
      if (email.isEmpty()) {
        return Optional.empty();
      }
      String link =
          UriComponentsBuilder.fromUri(links.page(properties.guestOrderUrl()))
              .queryParam("token", guestLinks.issueLink(order.id()))
              .build()
              .toUriString();
      return Optional.of(new Recipient(email.get(), "", Optional.empty(), Optional.of(link)));
    }
    return order
        .customerId()
        .flatMap(id ->
            customers
                .find(id)
                .map(contact ->
                    new Recipient(
                        contact.email(), contact.name(), Optional.of(id), Optional.empty())));
  }

  /**
   * Who an order's email goes to.
   *
   * @param email their address
   * @param name their name; empty for a guest, whose address nobody confirmed, so no email carries
   *     words they typed (KAN-329)
   * @param customerId the signed-in customer, empty for a guest
   * @param link a guest's link to the order, empty for a signed-in customer
   */
  record Recipient(String email, String name, Optional<UUID> customerId, Optional<String> link) {}
}
