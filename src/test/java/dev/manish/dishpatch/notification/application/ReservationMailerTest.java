package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.Reservations;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.shared.web.StorefrontLinks;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class ReservationMailerTest {

  private static final Instant HALF_PAST_SIX = Instant.parse("2027-03-12T23:30:00Z");
  private static final String GUEST = TestData.email();
  private static final String INBOX = TestData.email();
  private static final String REPLY_TO = TestData.email();

  private final UUID id = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final Reservations reservations = mock(Reservations.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private final Mailer mail = mock(Mailer.class);
  private final ReservationMailer mailer =
      new ReservationMailer(
          reservations,
          locations,
          settings,
          new OrderEmailProperties(URI.create("https://shop.test/orders/lookup")),
          new StorefrontLinks(mock(StorefrontHosts.class)),
          new LocationInbox(locations, owners),
          mail,
          new TransactionTemplate(mock(PlatformTransactionManager.class)));

  @BeforeEach
  void bookedAtMainStreet() {
    found(ReservationStatus.BOOKED);
    when(locations.find(location))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(location)));
    when(locations.contactEmail(location)).thenReturn(Optional.of(INBOX));
    when(settings.forLocation(location))
        .thenReturn(new Choice(true, true, true, Optional.of(REPLY_TO)));
    when(reservations.issueLink(id)).thenReturn("tok");
  }

  @ParameterizedTest
  @CsvSource({
    "BOOKED, Your table at Main Street is booked",
    "CHANGED, Your reservation at Main Street has changed",
    "REMINDER, Reminder: your table at Main Street",
  })
  void guest_hearsTheTimeOnTheLocationsClock_withTheirLinkAndTheReplyTo(
      ReservationEmail email, String subject) {
    send(email);

    MailMessage sent = sent();
    assertThat(sent.to()).isEqualTo(GUEST);
    assertThat(sent.subject()).isEqualTo(subject);
    assertThat(sent.template()).isEqualTo("reservation");
    assertThat(sent.replyTo()).isEqualTo(REPLY_TO);
    assertThat(sent.variables())
        .containsEntry("update", email.name())
        .containsEntry("partySize", 4)
        .containsEntry("startsAt", "Friday, March 12 at 6:30 PM EST")
        .containsEntry("address", "1 Main St, New York")
        .containsEntry("link", "https://shop.test/reservations?token=tok");
  }

  @Test
  void guest_hearsOfCancellation_withoutLink() {
    found(ReservationStatus.CANCELLED);

    send(ReservationEmail.CANCELLED);

    assertThat(sent().subject()).isEqualTo("Your reservation at Main Street is cancelled");
    assertThat(sent().variables()).doesNotContainKey("link");
    verify(reservations, never()).issueLink(any());
  }

  @Test
  void location_hearsOfBooking_withThePhoneAndNote_andCanReplyToTheGuest() {
    send(ReservationEmail.LOCATION_BOOKED);

    assertThat(sent().to()).isEqualTo(INBOX);
    assertThat(sent().subject()).isEqualTo("New reservation at Main Street");
    assertThat(sent().template()).isEqualTo("reservation-notice");
    assertThat(sent().replyTo()).isEqualTo(GUEST);
    assertThat(sent().variables())
        .containsEntry("name", "Ana")
        .containsEntry("phone", "+12125550123")
        .containsEntry("note", "Window seat");
    verify(reservations, never()).issueLink(any());
  }

  @Test
  void locationWithoutContactEmail_isToldThroughTheOwner() {
    UUID owner = UUID.randomUUID();
    final String ownersEmail = TestData.email();
    found(ReservationStatus.CANCELLED);
    when(locations.contactEmail(location)).thenReturn(Optional.empty());
    when(owners.activeOwnerIds()).thenReturn(List.of(owner));
    when(owners.activeOwner(owner))
        .thenReturn(Optional.of(new OwnerContacts.OwnerContact(ownersEmail, "Bo")));

    send(ReservationEmail.LOCATION_CANCELLED);

    assertThat(sent().to()).isEqualTo(ownersEmail);
  }

  @Test
  void nothingIsSent_onceTheEmailIsNoLongerTrue() {
    // Moved to another time: the reminder for the old one is dropped.
    mailer.send(task(ReservationEmail.REMINDER, HALF_PAST_SIX.minusSeconds(3600)));
    send(ReservationEmail.CANCELLED);

    found(ReservationStatus.CANCELLED);
    send(ReservationEmail.BOOKED);
    send(ReservationEmail.CHANGED);
    send(ReservationEmail.REMINDER);
    send(ReservationEmail.LOCATION_BOOKED);

    found(ReservationStatus.BOOKED);
    when(locations.find(location)).thenReturn(Optional.empty());
    send(ReservationEmail.BOOKED);

    verify(mail, never()).send(any());
    verify(reservations, never()).issueLink(any());
  }

  private void send(ReservationEmail email) {
    mailer.send(task(email, HALF_PAST_SIX));
  }

  private ReservationEmailTask task(ReservationEmail email, Instant startsAt) {
    return new ReservationEmailTask(id, email, startsAt, UUID.randomUUID(), "request-1");
  }

  private MailMessage sent() {
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    return sent.getValue();
  }

  private void found(ReservationStatus status) {
    when(reservations.find(id))
        .thenReturn(
            Optional.of(
                new ReservationView(
                    id,
                    location,
                    status,
                    4,
                    HALF_PAST_SIX,
                    new ReservationView.Guest(
                        "Ana", Optional.of(GUEST), "+12125550123", "Window seat"))));
  }
}
