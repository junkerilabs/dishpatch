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
import dev.manish.dishpatch.payment.DisputeNotices;
import dev.manish.dishpatch.payment.DisputeNotices.DisputeNotice;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DisputeAlertMailerTest {

  private static final String NAME = TestData.fullName();

  private final UUID disputeId = UUID.randomUUID();
  private final UUID ownerId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final String email = TestData.email();
  private final DisputeNotices disputes = mock(DisputeNotices.class);
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final Mailer mailer = mock(Mailer.class);
  private final DisputeAlertMailer alertMailer =
      new DisputeAlertMailer(disputes, owners, locations, mailer);
  private final DisputeAlertTask task =
      new DisputeAlertTask(disputeId, ownerId, UUID.randomUUID(), "req-1");

  @Test
  void aDispute_namesTheOrderTheAmountAndTheDeadline_onTheLocationsClock() {
    owner();
    dispute(false, Optional.of(Instant.parse("2027-01-05T04:59:59Z")));
    when(locations.find(locationId)).thenReturn(Optional.of(profile()));

    alertMailer.send(task);

    MailMessage message = sent();
    assertThat(message.to()).isEqualTo(email);
    assertThat(message.subject()).isEqualTo("A customer disputed the payment for order MS-1");
    assertThat(message.template()).isEqualTo("dispute-opened");
    assertThat(message.variables())
        .containsEntry("name", NAME)
        .containsEntry("location", "Main Street")
        .containsEntry("orderNumber", "MS-1")
        .containsEntry("amount", "$40.00")
        .containsEntry("inquiry", false)
        .containsEntry("dueBy", "Monday, January 4, 2027 at 11:59 PM EST");
  }

  @Test
  void anInquiryWithNoDeadline_atAnArchivedLocation_isStillSent() {
    owner();
    dispute(true, Optional.empty());
    when(locations.find(locationId)).thenReturn(Optional.empty());

    alertMailer.send(task);

    assertThat(sent().variables())
        .containsEntry("inquiry", true)
        .doesNotContainKeys("dueBy", "location");
  }

  @Test
  void closedDisputes_andFormerOwners_getNothing() {
    owner();
    when(disputes.findOpen(disputeId)).thenReturn(Optional.empty());
    alertMailer.send(task);

    dispute(false, Optional.empty());
    when(owners.activeOwner(ownerId)).thenReturn(Optional.empty());
    alertMailer.send(task);

    verifyNoInteractions(mailer);
  }

  private void owner() {
    when(owners.activeOwner(ownerId)).thenReturn(Optional.of(new OwnerContact(email, NAME)));
  }

  private void dispute(boolean inquiry, Optional<Instant> dueBy) {
    when(disputes.findOpen(disputeId))
        .thenReturn(
            Optional.of(
                new DisputeNotice(locationId, "MS-1", Money.of("40.00", "USD"), inquiry, dueBy)));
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

  private MailMessage sent() {
    ArgumentCaptor<MailMessage> captor = ArgumentCaptor.forClass(MailMessage.class);
    verify(mailer).send(captor.capture());
    return captor.getValue();
  }
}
