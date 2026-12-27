package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.printing.application.PrinterLogins.PrinterLogin;
import dev.manish.dishpatch.printing.application.Printers.PrinterStatus;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts;
import dev.manish.dishpatch.printing.infrastructure.PrinterSightings;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;

/** The choices the login service makes before and after it asks the broker (KAN-293). */
class PrinterLoginsTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID PRINTER = UUID.randomUUID();
  private static final UUID MANAGER = UUID.randomUUID();
  private static final String CPU_ID = "60A44C3B0F12";

  private final Printers printers = mock(Printers.class);
  private final BrokerAccounts broker = mock(BrokerAccounts.class);
  private final PrintingSettings settings = mock(PrintingSettings.class);
  private final PrinterSightings sightings = mock(PrinterSightings.class);

  @SuppressWarnings("unchecked")
  private final ObjectProvider<BrokerAccounts> accounts = mock(ObjectProvider.class);

  private final PrinterLogins logins =
      new PrinterLogins(
          printers, accounts, settings, sightings, mock(ApplicationEventPublisher.class));

  private final Printer printer = new Printer(LOCATION, CPU_ID, "Kitchen", PrinterRole.KITCHEN);

  @BeforeEach
  void setUp() {
    given(printers.get(LOCATION, PRINTER)).willReturn(new PrinterStatus(printer, false));
    given(accounts.getIfAvailable()).willReturn(broker);
    given(settings.host()).willReturn("mqtt.example.test");
    given(settings.port()).willReturn(8883);
    given(settings.tls()).willReturn(true);
    given(broker.create(eq(CPU_ID), anyString())).willReturn(true);
  }

  @Test
  void issue_unclaimedWithoutLogin_getsFreshPasswordForItsCpuId() {
    PrinterLogin login = logins.issue(LOCATION, PRINTER, MANAGER);

    assertThat(login.username()).isEqualTo(CPU_ID);
    assertThat(login.password()).hasSize(43);
    assertThat(login.host()).isEqualTo("mqtt.example.test");
    verify(broker).create(CPU_ID, login.password());
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issue_claimed_replacesTheLogin() {
    Instant now = Instant.now();
    printer.startClaim("hash", now.plusSeconds(60));
    printer.claim(hash -> true, now);

    PrinterLogin login = logins.issue(LOCATION, PRINTER, MANAGER);

    verify(broker).replace(CPU_ID, login.password());
    verify(broker, never()).create(anyString(), anyString());
  }

  @Test
  void issue_twice_givesDifferentPasswords() {
    assertThat(logins.issue(LOCATION, PRINTER, MANAGER).password())
        .isNotEqualTo(logins.issue(LOCATION, PRINTER, MANAGER).password());
  }

  @Test
  void issue_unclaimedThatHasLogin_isRefusedWithoutChangingIt() {
    given(broker.create(eq(CPU_ID), anyString())).willReturn(false);

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_LOGIN_EXISTS));
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issue_unclaimedWhoseCpuIdAnotherRestaurantClaimed_isRefusedWithoutAsking() {
    given(sightings.isClaimed(CPU_ID)).willReturn(true);

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_LOGIN_EXISTS));
    verify(broker, never()).create(anyString(), anyString());
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issue_whilePrintingIsOff_isRefused() {
    given(accounts.getIfAvailable()).willReturn(null);

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTING_OFF));
  }

  @Test
  void issue_brokerUnreachable_isServiceUnavailable() {
    willThrow(new BrokerAccounts.BrokerAccountException("no answer"))
        .given(broker)
        .create(eq(CPU_ID), any());

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.SERVICE_UNAVAILABLE));
  }

  @Test
  void login_neverShowsItsPasswordInText() {
    PrinterLogin login = logins.issue(LOCATION, PRINTER, MANAGER);

    assertThat(login.toString()).contains(CPU_ID).doesNotContain(login.password());
  }
}
