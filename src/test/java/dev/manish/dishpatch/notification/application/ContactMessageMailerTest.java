package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.inquiry.ContactMessageView;
import dev.manish.dishpatch.inquiry.ContactMessageView.Sender;
import dev.manish.dishpatch.inquiry.ContactMessages;
import dev.manish.dishpatch.inquiry.ContactSubject;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Who the emails about a guest's message go to and what they say. */
class ContactMessageMailerTest {

  private static final String GUEST = TestData.email();
  private static final String INBOX = TestData.email();

  private final UUID id = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final ContactMessages messages = mock(ContactMessages.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private final Mailer mail = mock(Mailer.class);
  private final ContactMessageMailer mailer =
      new ContactMessageMailer(
          messages,
          locations,
          settings,
          new LocationInbox(locations, owners),
          new RecipientLimit(new InMemoryBuckets(Duration.ofHours(1))),
          mail);

  @BeforeEach
  void anaAskedMainStreet() {
    when(messages.find(id))
        .thenReturn(
            Optional.of(
                new ContactMessageView(
                    id,
                    location,
                    Instant.parse("2027-03-08T18:00:00Z"),
                    ContactSubject.ORDER_PROBLEM,
                    "The rice was missing.",
                    new Sender("Ana", GUEST, null))));
    when(locations.find(location))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(location)));
    when(locations.contactEmail(location)).thenReturn(Optional.of(INBOX));
    when(settings.forLocation(location)).thenReturn(Choice.DEFAULT);
  }

  @Test
  void guest_isToldItArrived_withoutTheirNameOrMessage() {
    MailMessage sent = send(InquiryEmail.GUEST);
    assertThat(sent.guest()).isTrue();

    assertThat(sent.to()).isEqualTo(GUEST);
    assertThat(sent.subject()).isEqualTo("Main Street received your message");
    assertThat(sent.template()).isEqualTo("contact-message");
    assertThat(sent.variables()).containsOnlyKeys("locationName", "locationPhone");
  }

  @Test
  void location_getsTheMessage_andCanReplyToTheGuest() {
    MailMessage sent = send(InquiryEmail.LOCATION);
    assertThat(sent.guest()).isFalse();

    assertThat(sent.to()).isEqualTo(INBOX);
    assertThat(sent.replyTo()).isEqualTo(GUEST);
    assertThat(sent.subject()).isEqualTo("New message at Main Street: Problem with an order");
    assertThat(sent.template()).isEqualTo("contact-message-notice");
    assertThat(sent.variables())
        .containsEntry("message", "The rice was missing.")
        .doesNotContainKey("phone");
  }

  @Test
  void withNoContactEmail_theOwnerGetsIt() {
    UUID owner = UUID.randomUUID();
    String ownerEmail = TestData.email();
    when(locations.contactEmail(location)).thenReturn(Optional.empty());
    when(owners.activeOwnerIds()).thenReturn(List.of(owner));
    when(owners.activeOwner(owner)).thenReturn(Optional.of(new OwnerContact(ownerEmail, "Sam")));

    assertThat(send(InquiryEmail.LOCATION).to()).isEqualTo(ownerEmail);
  }

  @Test
  void guestsAddress_getsOnlyItsShareOfConfirmations_andTheLocationEveryMessage() {
    for (int i = 0; i < RecipientLimit.EMAILS_PER_HOUR + 2; i++) {
      mailer.send(new ContactMessageEmailTask(id, InquiryEmail.GUEST, UUID.randomUUID(), "r"));
      mailer.send(new ContactMessageEmailTask(id, InquiryEmail.LOCATION, UUID.randomUUID(), "r"));
    }

    verify(mail, times(2 * RecipientLimit.EMAILS_PER_HOUR + 2)).send(any());
  }

  @Test
  void nothingIsSent_onceTheMessageWasDeleted() {
    when(messages.find(id)).thenReturn(Optional.empty());

    mailer.send(new ContactMessageEmailTask(id, InquiryEmail.LOCATION, UUID.randomUUID(), "r"));

    verify(mail, never()).send(any());
  }

  private MailMessage send(InquiryEmail email) {
    mailer.send(new ContactMessageEmailTask(id, email, UUID.randomUUID(), "request-1"));
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    return sent.getValue();
  }
}
