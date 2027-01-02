package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.inquiry.CateringInquiries;
import dev.manish.dishpatch.inquiry.CateringInquiryReceived;
import dev.manish.dishpatch.inquiry.CateringInquiryView;
import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import dev.manish.dishpatch.notification.domain.LocationEmailSettings.Choice;
import dev.manish.dishpatch.shared.ratelimit.InMemoryBuckets;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The emails about a catering inquiry: when they are scheduled and what they say. */
class CateringInquiryMailerTest {

  private static final Instant NOW = Instant.parse("2027-03-08T18:00:00Z");
  private static final String GUEST = TestData.email();
  private static final String INBOX = TestData.email();

  private final UUID id = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final CateringInquiries inquiries = mock(CateringInquiries.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final OrderEmailSettings settings = mock(OrderEmailSettings.class);
  private final Mailer mail = mock(Mailer.class);
  private final CateringInquiryMailer mailer =
      new CateringInquiryMailer(
          inquiries,
          locations,
          settings,
          new LocationInbox(locations, mock(OwnerContacts.class)),
          new RecipientLimit(new InMemoryBuckets(Duration.ofHours(1))),
          mail);

  @BeforeEach
  void askedForWeddingAtMainStreet() {
    when(inquiries.find(id))
        .thenReturn(
            Optional.of(
                new CateringInquiryView(
                    id,
                    location,
                    InquiryStatus.NEW,
                    NOW,
                    new CateringInquiryView.Event(
                        Instant.parse("2027-06-12T16:00:00Z"), 120, Handover.DELIVERY, "Tacos"),
                    new CateringInquiryView.Contact("Ana", GUEST, "+12125550123"))));
    when(locations.find(location))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(location)));
    when(locations.contactEmail(location)).thenReturn(Optional.of(INBOX));
    when(settings.forLocation(location)).thenReturn(Choice.DEFAULT);
  }

  @Test
  void newInquiry_schedulesOneEmailEach() {
    SchedulerClient scheduler = mock(SchedulerClient.class);
    CateringInquiryEmails emails =
        new CateringInquiryEmails(scheduler, Clock.fixed(NOW, ZoneOffset.UTC));

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      emails.onCateringInquiryReceived(new CateringInquiryReceived(id));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<CateringInquiryEmailTask>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(scheduled.capture());
    assertThat(scheduled.getAllValues())
        .extracting(SchedulableInstance::getId)
        .containsExactly("%s-GUEST".formatted(id), "%s-LOCATION".formatted(id));
  }

  @Test
  void guest_isToldItArrived_withoutAnyTextOfTheirs() {
    MailMessage sent = send(InquiryEmail.GUEST);
    assertThat(sent.guest()).isTrue();

    assertThat(sent.to()).isEqualTo(GUEST);
    assertThat(sent.subject()).isEqualTo("Main Street received your catering request");
    assertThat(sent.template()).isEqualTo("catering-inquiry");
    assertThat(sent.variables())
        .containsEntry("time", "Saturday, June 12, 2027 at 12:00 PM EDT")
        .containsEntry("guests", 120)
        .doesNotContainKeys("name", "message");
  }

  @Test
  void location_getsTheWholeInquiry_andCanReplyToTheGuest() {
    MailMessage sent = send(InquiryEmail.LOCATION);
    assertThat(sent.guest()).isFalse();

    assertThat(sent.to()).isEqualTo(INBOX);
    assertThat(sent.replyTo()).isEqualTo(GUEST);
    assertThat(sent.template()).isEqualTo("catering-inquiry-notice");
    assertThat(sent.variables())
        .containsEntry("handover", "DELIVERY")
        .containsEntry("phone", "+12125550123")
        .containsEntry("message", "Tacos");
  }

  @Test
  void nothingIsSent_onceTheLocationIsGone() {
    when(locations.find(location)).thenReturn(Optional.empty());

    mailer.send(new CateringInquiryEmailTask(id, InquiryEmail.GUEST, UUID.randomUUID(), "r"));

    verify(mail, never()).send(any());
  }

  private MailMessage send(InquiryEmail email) {
    mailer.send(new CateringInquiryEmailTask(id, email, UUID.randomUUID(), "request-1"));
    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mail).send(sent.capture());
    return sent.getValue();
  }
}
