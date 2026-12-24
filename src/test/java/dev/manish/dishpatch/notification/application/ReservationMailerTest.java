package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class ReservationMailerTest {

  private static final String GUEST = TestData.email();
  private static final String REPLY_TO = TestData.email();

  private final UUID id = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final Reservations reservations = mock(Reservations.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private final Mailer mail = mock(Mailer.class);
  private final ReservationMailer mailer =
      new ReservationMailer(
          reservations,
          locations,
          settings,
          new OrderEmailProperties(URI.create("https://shop.test/orders/lookup")),
          new StorefrontLinks(mock(StorefrontHosts.class)),
          mail,
          new TransactionTemplate(mock(PlatformTransactionManager.class)));

  @Test
  void guest_hearsTheTimeOnTheLocationsClock_withTheirLinkAndTheReplyTo() {
    found(ReservationStatus.BOOKED);
    when(locations.find(location))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(location)));
    when(settings.forLocation(location))
        .thenReturn(new Choice(true, true, true, Optional.of(REPLY_TO)));
    when(reservations.issueLink(id)).thenReturn("tok");

    mailer.send(id, ReservationEmail.BOOKED);

    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    assertThat(sent.getValue().to()).isEqualTo(GUEST);
    assertThat(sent.getValue().subject()).isEqualTo("Your table at Main Street is booked");
    assertThat(sent.getValue().template()).isEqualTo("reservation");
    assertThat(sent.getValue().replyTo()).isEqualTo(REPLY_TO);
    assertThat(sent.getValue().variables())
        .containsEntry("partySize", 4)
        .containsEntry("startsAt", "Friday, March 12 at 6:30 PM EST")
        .containsEntry("address", "1 Main St, New York")
        .containsEntry("link", "https://shop.test/reservations?token=tok");
  }

  @Test
  void nothingIsSent_onceTheBookingIsCancelledOrTheLocationIsGone() {
    found(ReservationStatus.CANCELLED);
    when(locations.find(location))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(location)));
    mailer.send(id, ReservationEmail.BOOKED);

    found(ReservationStatus.BOOKED);
    when(locations.find(location)).thenReturn(Optional.empty());
    mailer.send(id, ReservationEmail.BOOKED);

    verify(mail, never()).send(any());
    verify(reservations, never()).issueLink(any());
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
                    Instant.parse("2027-03-12T23:30:00Z"),
                    new ReservationView.Guest("Ana", GUEST, "+12125550123", ""))));
  }
}
