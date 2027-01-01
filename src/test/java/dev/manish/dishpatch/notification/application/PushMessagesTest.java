package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.PhoneApp;
import dev.manish.dishpatch.notification.domain.PushKind;
import dev.manish.dishpatch.notification.domain.PushMessage;
import dev.manish.dishpatch.notification.domain.PushSender;
import dev.manish.dishpatch.notification.domain.PushSender.Handover;
import dev.manish.dishpatch.notification.domain.QuietHours;
import dev.manish.dishpatch.notification.domain.StaffEvent;
import dev.manish.dishpatch.notification.infrastructure.PushChoices;
import dev.manish.dishpatch.notification.infrastructure.PushPhones;
import dev.manish.dishpatch.notification.infrastructure.PushPhones.Phone;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.payment.DisputeNotices;
import dev.manish.dishpatch.payment.DisputeNotices.DisputeNotice;
import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.printing.OfflinePrinters;
import dev.manish.dishpatch.printing.OfflinePrinters.OfflinePrinter;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.Reservations;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PushMessagesTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID SUBJECT = UUID.randomUUID();
  private static final Phone PHONE = new Phone(UUID.randomUUID(), "ExponentPushToken[one]");

  private final OrderLookup orders = mock(OrderLookup.class);
  private final Reservations reservations = mock(Reservations.class);
  private final DisputeNotices disputes = mock(DisputeNotices.class);
  private final OfflinePrinters printers = mock(OfflinePrinters.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final RestaurantNames restaurants = mock(RestaurantNames.class);
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final ManagedLocations staffLocations = mock(ManagedLocations.class);
  private final PushPhones phones = mock(PushPhones.class);
  private final PushChoices choices = mock(PushChoices.class);
  private final PushSender sender = mock(PushSender.class);
  private final PushMessages messages = messages();

  private PushMessages messages() {
    StaticListableBeanFactory beans = new StaticListableBeanFactory(Map.of("sender", sender));
    return new PushMessages(
        orders,
        reservations,
        disputes,
        printers,
        locations,
        restaurants,
        owners,
        staffLocations,
        phones,
        choices,
        beans.getBeanProvider(PushSender.class),
        new TransactionTemplate(mock(PlatformTransactionManager.class)),
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  @BeforeEach
  void openRestaurant() {
    given(restaurants.currentName()).willReturn("Momo House");
    given(locations.find(LOCATION))
        .willReturn(Optional.of(OrderConfirmationMailerTest.location(LOCATION)));
    given(phones.of(any(UUID.class), any())).willReturn(List.of(PHONE));
    given(phones.ofOrder(any())).willReturn(List.of(PHONE));
    given(phones.of(anyCollection(), any()))
        .willAnswer(call -> call.<List<UUID>>getArgument(0).isEmpty() ? List.of() : List.of(PHONE));
    given(sender.send(anyList())).willReturn(List.of(new Handover(Optional.of("receipt"), false)));
  }

  @Test
  void aMessage_isKeptWithItsReceipt_soTheAppCanBeFoundGoneLater() {
    order(OrderStatus.CONFIRMED);

    assertThat(messages.send(task(PushKind.ORDER_ACCEPTED, NOW)))
        .isEqualTo(Map.of("receipt", PHONE.id()));

    given(sender.deadAmong(Set.of("receipt"))).willReturn(Set.of("receipt"));
    messages.checkReceipts(Map.of("receipt", PHONE.id()));
    verify(phones).removeDead(List.of(PHONE.id()));
  }

  @Test
  void anOutage_failsTheTask_andForgetsNobody() {
    order(OrderStatus.CANCELLED);
    given(sender.send(anyList())).willThrow(new IllegalStateException("503"));

    PushTask task = task(PushKind.ORDER_CANCELLED, NOW);
    assertThatIllegalStateException().isThrownBy(() -> messages.send(task));
    verify(phones, never()).removeAllOfOrder(any());

    // Once it is old news it is dropped, and the guest's phone with it.
    messages.send(task(PushKind.ORDER_CANCELLED, NOW.minus(PushMessages.NEWS_FOR)));
    verify(phones).removeAllOfOrder(SUBJECT);
  }

  @Test
  void lateMessages_neverContradictNewerOnes() {
    order(OrderStatus.CANCELLED);
    messages.send(task(PushKind.ORDER_ACCEPTED, NOW));
    messages.send(task(PushKind.ORDER_READY, NOW));
    messages.send(task(PushKind.NEW_ORDER, NOW));
    messages.send(task(PushKind.PRINT_FAILED, NOW));
    OrderView moved = order(OrderStatus.CONFIRMED);
    given(moved.requestedTime()).willReturn(Optional.of(NOW.plus(Duration.ofHours(3))));
    messages.send(
        new PushTask(
            PushKind.ORDER_TIME_CHANGED,
            SUBJECT,
            NOW,
            NOW.plus(Duration.ofHours(2)),
            UUID.randomUUID(),
            "request"));

    verify(sender, never()).send(anyList());
  }

  @Test
  void onlyOwnersHearOfDisputes_whateverAnyoneElseChose() {
    UUID owner = UUID.randomUUID();
    UUID manager = UUID.randomUUID();
    given(owners.activeOwnerIds()).willReturn(List.of(owner));
    given(staffLocations.of(manager)).willReturn(Set.of(LOCATION));
    given(choices.followersOf(LOCATION, StaffEvent.CARD_DISPUTE))
        .willReturn(List.of(owner, manager));
    given(disputes.findOpen(SUBJECT))
        .willReturn(
            Optional.of(
                new DisputeNotice(
                    LOCATION, "MS-9", Money.of("40.00", "USD"), false, Optional.empty())));

    messages.send(task(PushKind.CARD_DISPUTE, NOW));

    verify(phones).of(List.of(owner), PhoneApp.STAFF);
    assertThat(sent().title()).isEqualTo("The payment for order MS-9 is disputed");
  }

  @Test
  void aBooking_isToldWithItsTimeAndSize_andNothingAboutTheGuest() {
    follower(StaffEvent.NEW_RESERVATION);
    given(reservations.find(SUBJECT))
        .willReturn(
            Optional.of(
                new ReservationView(
                    SUBJECT,
                    LOCATION,
                    ReservationStatus.BOOKED,
                    4,
                    Instant.parse("2027-03-19T22:00:00Z"),
                    new ReservationView.Guest("Ana", Optional.empty(), "+12175550123", "Nuts"))));

    messages.send(task(PushKind.NEW_RESERVATION, NOW));

    assertThat(sent().title()).isEqualTo("New booking for 4");
    assertThat(sent().body())
        .startsWith("Friday, March 19 at")
        .doesNotContain("Ana", "+12175550123", "Nuts");
  }

  @Test
  void aPrinter_isToldOnlyWhileItIsStillOffline() {
    follower(StaffEvent.PRINTER_OFFLINE);
    given(printers.find(SUBJECT)).willReturn(Optional.empty());
    messages.send(task(PushKind.PRINTER_OFFLINE, NOW));
    verify(sender, never()).send(anyList());

    given(printers.find(SUBJECT)).willReturn(Optional.of(new OfflinePrinter(LOCATION, "Kitchen")));
    messages.send(task(PushKind.PRINTER_OFFLINE, NOW));
    assertThat(sent().title()).isEqualTo("The printer Kitchen is offline");
  }

  @Test
  void quietHours_andLeavingTheLocation_bothSilenceSomeone() {
    order(OrderStatus.PENDING);
    UUID person = follower(StaffEvent.NEW_ORDER);
    given(choices.quietHoursOf(person))
        .willReturn(
            Optional.of(new QuietHours(LocalTime.of(11, 0), LocalTime.of(13, 0), ZoneOffset.UTC)));
    messages.send(task(PushKind.NEW_ORDER, NOW));

    given(choices.quietHoursOf(person)).willReturn(Optional.empty());
    given(staffLocations.of(person)).willReturn(Set.of());
    messages.send(task(PushKind.NEW_ORDER, NOW));
    verify(sender, never()).send(anyList());

    given(staffLocations.of(person)).willReturn(Set.of(LOCATION));
    messages.send(task(PushKind.NEW_ORDER, NOW));
    assertThat(sent().title()).isEqualTo("New order MS-9");
  }

  private UUID follower(StaffEvent event) {
    UUID person = UUID.randomUUID();
    given(staffLocations.of(person)).willReturn(Set.of(LOCATION));
    given(choices.followersOf(LOCATION, event)).willReturn(List.of(person));
    return person;
  }

  private OrderView order(OrderStatus status) {
    OrderView order = mock(OrderView.class);
    given(order.id()).willReturn(SUBJECT);
    given(order.locationId()).willReturn(LOCATION);
    given(order.orderNumber()).willReturn("MS-9");
    given(order.status()).willReturn(status);
    given(order.customerId()).willReturn(Optional.empty());
    given(orders.find(SUBJECT)).willReturn(Optional.of(order));
    return order;
  }

  private static PushTask task(PushKind kind, Instant at) {
    return new PushTask(kind, SUBJECT, at, null, UUID.randomUUID(), "request");
  }

  private PushMessage sent() {
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<PushMessage>> sent = ArgumentCaptor.forClass(List.class);
    verify(sender).send(sent.capture());
    return sent.getValue().getFirst();
  }
}
