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
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.location.FeeWaiverNotice;
import dev.manish.dishpatch.location.FeeWaiverNotice.Reason;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

/** The emails to the owners when a plan stops turning the service fee off (KAN-233). */
class FeeWaiverAlertsTest {

  private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
  private static final Instant END = Instant.parse("2027-01-31T17:00:00Z");
  private static final String NAME = TestData.fullName();

  private final UUID tenantId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final UUID ownerId = UUID.randomUUID();
  private final String email = TestData.email();
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final Mailer mailer = mock(Mailer.class);
  private final FeeWaiverAlertMailer alertMailer =
      new FeeWaiverAlertMailer(owners, locations, mailer);

  @Test
  void eachActiveOwner_getsOneTaskPerNotice() {
    UUID second = UUID.randomUUID();
    when(owners.activeOwnerIds()).thenReturn(List.of(ownerId, second));
    FeeWaiverAlerts alerts =
        new FeeWaiverAlerts(owners, scheduler, Clock.fixed(NOW, ZoneOffset.UTC));

    try (var scope = TenantContext.open(tenantId)) {
      alerts.onNotice(new FeeWaiverNotice(locationId, Reason.CANCELED, END));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(captor.capture());
    assertThat(captor.getAllValues())
        .extracting(SchedulableInstance::getId)
        .containsExactly(
            "%s:CANCELED:%d:%s".formatted(locationId, END.toEpochMilli(), ownerId),
            "%s:CANCELED:%d:%s".formatted(locationId, END.toEpochMilli(), second));
    FeeWaiverAlertTask data =
        (FeeWaiverAlertTask) captor.getAllValues().getFirst().getTaskInstance().getData();
    assertThat(data.tenantId()).isEqualTo(tenantId);
    assertThat(captor.getValue().getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @ParameterizedTest
  @CsvSource({
    "CANCELED, The monthly plan for Main Street was cancelled",
    "PAYMENT_FAILED, The payment for the monthly plan of Main Street failed",
    "ENDED, The monthly plan for Main Street has ended",
  })
  void theEmail_saysWhatHappened_andWhen_onTheLocationsClock(Reason reason, String subject) {
    when(owners.activeOwner(ownerId)).thenReturn(Optional.of(new OwnerContact(email, NAME)));
    when(locations.find(locationId)).thenReturn(Optional.of(profile()));

    alertMailer.send(task(reason));

    ArgumentCaptor<MailMessage> sent = ArgumentCaptor.forClass(MailMessage.class);
    verify(mailer).send(sent.capture());
    assertThat(sent.getValue().to()).isEqualTo(email);
    assertThat(sent.getValue().subject()).isEqualTo(subject);
    assertThat(sent.getValue().template()).isEqualTo("fee-waiver");
    assertThat(sent.getValue().variables())
        .containsEntry("name", NAME)
        .containsEntry("location", "Main Street")
        .containsEntry("reason", reason.name())
        .containsEntry("endsAt", "Sunday, January 31, 2027 at 12:00 PM EST");
  }

  @Test
  void formerOwners_andArchivedLocations_getNothing() {
    when(locations.find(locationId)).thenReturn(Optional.of(profile()));
    when(owners.activeOwner(ownerId)).thenReturn(Optional.empty());
    alertMailer.send(task(Reason.ENDED));

    when(owners.activeOwner(ownerId)).thenReturn(Optional.of(new OwnerContact(email, NAME)));
    when(locations.find(locationId)).thenReturn(Optional.empty());
    alertMailer.send(task(Reason.ENDED));

    verify(mailer, never()).send(any());
  }

  private FeeWaiverAlertTask task(Reason reason) {
    return new FeeWaiverAlertTask(locationId, reason, END, ownerId, tenantId, "req-1");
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
}
