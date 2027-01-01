package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.PhoneApp;
import dev.manish.dishpatch.notification.domain.PushKind;
import dev.manish.dishpatch.notification.infrastructure.PushPhones;
import dev.manish.dishpatch.order.GuestOrderLinks;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which phones get messages (KAN-371, KAN-414): those people are signed in on, and those that
 * follow a guest's order by its private link.
 */
@Service
public class PushRegistrations implements CustomerRecords {

  private final PushPhones phones;
  private final GuestOrderLinks links;
  private final OrderLookup orders;

  /**
   * Creates the service.
   *
   * @param phones the registered phones
   * @param links finds the guest's order a link opens
   * @param orders reads whether the order is still under way
   */
  PushRegistrations(PushPhones phones, GuestOrderLinks links, OrderLookup orders) {
    this.phones = phones;
    this.links = links;
    this.orders = orders;
  }

  /**
   * Registers the phone someone is signed in on. Doing it again changes nothing.
   *
   * @param userId the person
   * @param app the app
   * @param pushToken what the push service calls the app on the phone
   * @return the phone's id, to remove it with at sign-out
   */
  @Transactional
  public UUID register(UUID userId, PhoneApp app, String pushToken) {
    return phones
        .ofPerson(userId, app, pushToken)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such account"));
  }

  /**
   * Stops messages to a phone. A phone that is gone already is no error.
   *
   * @param phoneId the phone, whose id only the app on it knows
   */
  @Transactional
  public void remove(UUID phoneId) {
    phones.remove(phoneId);
  }

  /**
   * Registers a guest's phone for the one order their link opens.
   *
   * @param token the token from the order's link
   * @param pushToken what the push service calls the restaurant's app on the phone
   * @return the phone's id
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the link opens none,
   *     or {@link NotificationErrorCode#ORDER_OVER} when nothing more follows on it
   */
  @Transactional
  public UUID follow(String token, String pushToken) {
    OrderView order =
        links
            .orderFor(token)
            .flatMap(orders::find)
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
    if (PushKind.nothingFollows(order.status())) {
      throw new DomainException(
          NotificationErrorCode.ORDER_OVER, "This order is finished, so no message follows");
    }
    return phones.ofGuest(order.id(), pushToken);
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of("phones", phones.registrationsOf(customer.userId()));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    phones.removeAllOf(customer.userId());
  }
}
