package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import dev.manish.dishpatch.support.TestData;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaymentAccountAlertMailerTest {

  private final UUID locationId = UUID.randomUUID();
  private final UUID ownerId = UUID.randomUUID();
  private final String email = TestData.email();
  private static final String NAME = TestData.fullName();
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final Mailer mailer = mock(Mailer.class);
  private final PaymentAccountAlertMailer alertMailer =
      new PaymentAccountAlertMailer(owners, locations, mailer);

  @Test
  void aPause_tellsTheOwnerWhichLocationAndWhy() {
    known();

    alertMailer.send(task(Reason.CHARGES_DISABLED));

    MailMessage message = sent();
    assertThat(message.to()).isEqualTo(email);
    assertThat(message.subject()).isEqualTo("Card payments are paused at Main Street");
    assertThat(message.template()).isEqualTo("payment-account-stopped");
    assertThat(message.variables())
        .containsEntry("name", NAME)
        .containsEntry("location", "Main Street")
        .containsEntry("disconnected", false);
  }

  @Test
  void aDisconnection_isMarkedSoTheEmailSaysSo() {
    known();

    alertMailer.send(task(Reason.DISCONNECTED));

    MailMessage message = sent();
    assertThat(message.subject()).isEqualTo("Stripe was disconnected at Main Street");
    assertThat(message.variables()).containsEntry("disconnected", true);
  }

  @Test
  void formerOwners_andGoneLocations_getNothing() {
    when(owners.activeOwner(ownerId)).thenReturn(Optional.empty());
    when(locations.find(locationId)).thenReturn(Optional.of(profile()));
    alertMailer.send(task(Reason.CHARGES_DISABLED));

    when(owners.activeOwner(ownerId)).thenReturn(Optional.of(new OwnerContact(email, NAME)));
    when(locations.find(locationId)).thenReturn(Optional.empty());
    alertMailer.send(task(Reason.CHARGES_DISABLED));

    verifyNoInteractions(mailer);
  }

  private void known() {
    when(owners.activeOwner(ownerId)).thenReturn(Optional.of(new OwnerContact(email, NAME)));
    when(locations.find(locationId)).thenReturn(Optional.of(profile()));
  }

  private LocationProfile profile() {
    return new LocationProfile(
        locationId,
        "Main Street",
        null,
        "+1617555" + TestData.digits(4),
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        true);
  }

  private PaymentAccountAlertTask task(Reason reason) {
    return new PaymentAccountAlertTask(locationId, ownerId, reason, UUID.randomUUID(), "req-1");
  }

  private MailMessage sent() {
    ArgumentCaptor<MailMessage> captor = ArgumentCaptor.forClass(MailMessage.class);
    verify(mailer).send(captor.capture());
    return captor.getValue();
  }
}
