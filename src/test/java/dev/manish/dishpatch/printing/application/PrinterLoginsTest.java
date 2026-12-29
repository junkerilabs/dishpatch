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
import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts;
import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterClaims;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** The choices the login service makes before and after it asks the broker (KAN-293). */
class PrinterLoginsTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID PRINTER = UUID.randomUUID();
  private static final UUID MANAGER = UUID.randomUUID();
  private static final UUID OPERATOR = UUID.randomUUID();
  private static final String CPU_ID = "60A44C3B0F12";

  private final Printers printers = mock(Printers.class);
  private final BrokerAccounts broker = mock(BrokerAccounts.class);
  private final PrintingSettings settings = mock(PrintingSettings.class);
  private final PrinterClaims claims = mock(PrinterClaims.class);
  private final LocationBrokerRepository ownBrokers = mock(LocationBrokerRepository.class);
  private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
  private final TransactionStatus transaction = mock(TransactionStatus.class);

  @SuppressWarnings("unchecked")
  private final ObjectProvider<BrokerAccounts> accounts = mock(ObjectProvider.class);

  private final PrinterLogins logins =
      new PrinterLogins(
          printers,
          accounts,
          settings,
          claims,
          ownBrokers,
          mock(ApplicationEventPublisher.class),
          new TransactionTemplate(transactions));

  private final Printer printer = new Printer(LOCATION, CPU_ID, "Kitchen", PrinterRole.KITCHEN);

  @BeforeEach
  void setUp() {
    given(printers.get(LOCATION, PRINTER)).willReturn(new PrinterStatus(printer, false));
    given(accounts.getIfAvailable()).willReturn(broker);
    given(settings.host()).willReturn("mqtt.example.test");
    given(settings.port()).willReturn(8883);
    given(settings.tls()).willReturn(true);
    given(transactions.getTransaction(any())).willReturn(transaction);
  }

  private void claim() {
    Instant now = Instant.now();
    printer.startClaim("hash", now.plusSeconds(60));
    printer.claim(hash -> true, now);
  }

  @Test
  void issue_claimed_replacesTheLoginOfItsCpuId() {
    claim();

    PrinterLogin login = logins.issue(LOCATION, PRINTER, MANAGER);

    assertThat(login.username()).isEqualTo(CPU_ID);
    assertThat(login.password()).hasSize(43);
    assertThat(login.host()).isEqualTo("mqtt.example.test");
    verify(broker).replace(CPU_ID, login.password());
  }

  @Test
  void issue_twice_givesDifferentPasswords() {
    claim();

    assertThat(logins.issue(LOCATION, PRINTER, MANAGER).password())
        .isNotEqualTo(logins.issue(LOCATION, PRINTER, MANAGER).password());
  }

  @Test
  void issue_unclaimed_isRefusedWithoutAskingTheBroker() {
    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_NOT_CLAIMED));
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issue_locationWithItsOwnBroker_isRefusedWithoutAskingTheBroker() {
    claim();
    given(ownBrokers.findByLocationId(LOCATION))
        .willReturn(Optional.of(mock(LocationBroker.class)));

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_USES_OWN_BROKER));
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issueFirst_cpuIdSomeRestaurantAdded_replacesItsLogin() {
    given(claims.endWaitingCodes(CPU_ID)).willReturn(1);

    PrinterLogin login = logins.issueFirst(CPU_ID, OPERATOR);

    assertThat(login.username()).isEqualTo(CPU_ID);
    verify(broker).replace(CPU_ID, login.password());
  }

  @Test
  void issueFirst_cpuIdSomeRestaurantClaimed_isRefusedAndEndsNoCodes() {
    given(claims.endWaitingCodes(CPU_ID)).willReturn(1);
    given(claims.isClaimedOnPlatform(CPU_ID)).willReturn(true);

    assertThatThrownBy(() -> logins.issueFirst(CPU_ID, OPERATOR))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_ALREADY_CLAIMED));
    verify(transaction).setRollbackOnly();
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issueFirst_claimedWhileTheBrokerChangesTheLogin_isRefused() {
    given(claims.endWaitingCodes(CPU_ID)).willReturn(1, 0);
    given(claims.isClaimedOnPlatform(CPU_ID)).willReturn(false, true);

    assertThatThrownBy(() -> logins.issueFirst(CPU_ID, OPERATOR))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTER_ALREADY_CLAIMED));
    verify(broker).replace(eq(CPU_ID), anyString());
  }

  @Test
  void issueFirst_cpuIdNoRestaurantAdded_isNotFound() {
    assertThatThrownBy(() -> logins.issueFirst(CPU_ID, OPERATOR))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    verify(broker, never()).replace(anyString(), anyString());
  }

  @Test
  void issue_whilePrintingIsOff_isRefused() {
    claim();
    given(accounts.getIfAvailable()).willReturn(null);

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINTING_OFF));
  }

  @Test
  void issue_brokerUnreachable_isServiceUnavailable() {
    claim();
    willThrow(new BrokerAccounts.BrokerAccountException("no answer"))
        .given(broker)
        .replace(anyString(), any());

    assertThatThrownBy(() -> logins.issue(LOCATION, PRINTER, MANAGER))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.SERVICE_UNAVAILABLE));
  }

  @Test
  void login_neverShowsItsPasswordInText() {
    claim();
    PrinterLogin login = logins.issue(LOCATION, PRINTER, MANAGER);

    assertThat(login.toString()).contains(CPU_ID).doesNotContain(login.password());
  }
}
