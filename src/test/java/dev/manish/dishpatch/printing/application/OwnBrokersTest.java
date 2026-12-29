package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.BrokerServer;
import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.BrokerCheck;
import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterClaims;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;

/** Switching a location between the platform's broker and its own (KAN-210). */
class OwnBrokersTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final IfMatch PLATFORM = IfMatch.require("\"0\"");
  private static final IfMatch FIRST = IfMatch.require("\"1\"");
  private static final BrokerServer SERVER = server("mqtt.example.com");
  private static final String PASSWORD = TestData.password();
  private static final String KEYSET = ThrowawayKeysets.generate();

  private static final PrintingSettings SETTINGS =
      new PrintingSettings(
          false,
          "",
          8883,
          true,
          "",
          "",
          "PrintSuccess",
          "heartbeat",
          Duration.ofSeconds(1),
          1,
          Duration.ofSeconds(90));

  private final LocationBrokerRepository repository = mock(LocationBrokerRepository.class);
  private final PrinterClaims claims = mock(PrinterClaims.class);
  private final Locations locations = mock(Locations.class);
  private final BrokerCheck check = mock(BrokerCheck.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final BrokerPasswords passwords = new BrokerPasswords(ThrowawayKeysets.cipher(KEYSET));
  private final OwnBrokers brokers = service(passwords);
  private TenantContext.Scope tenant;

  @BeforeEach
  void setUp() {
    tenant = TenantContext.open(UUID.randomUUID());
    given(locations.isActive(LOCATION)).willReturn(true);
    given(repository.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));
  }

  @AfterEach
  void tearDown() {
    tenant.close();
  }

  @Test
  void get_locationOnThePlatformsBroker_isVersionZero() {
    assertThat(brokers.get(LOCATION)).isEqualTo(new OwnBrokers.Current(Optional.empty(), 0));
  }

  @Test
  void use_brokerThatPassesItsTest_isSavedWithItsPasswordEncrypted_andAudited() {
    OwnBrokers.Current current = brokers.use(LOCATION, PLATFORM, SERVER, PASSWORD);

    assertThat(current).isEqualTo(new OwnBrokers.Current(Optional.of(SERVER), 1));
    ArgumentCaptor<PrintingSettings> tested = ArgumentCaptor.captor();
    verify(check).requireWorking(tested.capture());
    assertThat(tested.getValue().host()).isEqualTo("mqtt.example.com");
    assertThat(tested.getValue().password()).isEqualTo(PASSWORD);
    ArgumentCaptor<LocationBroker> saved = ArgumentCaptor.captor();
    verify(repository).saveAndFlush(saved.capture());
    String stored = saved.getValue().getPasswordEncrypted();
    assertThat(stored).doesNotContain(PASSWORD);
    assertThat(passwords.decrypt(stored, LOCATION)).isEqualTo(PASSWORD);
    ArgumentCaptor<Object> event = ArgumentCaptor.captor();
    verify(events).publishEvent(event.capture());
    assertThat((AuditEvent) event.getValue())
        .satisfies(audit -> {
          assertThat(audit.action()).isEqualTo("PRINTER_BROKER_CHANGED");
          assertThat(audit.toString()).doesNotContain(PASSWORD);
        });
  }

  @Test
  void use_brokerThatFailsItsTest_savesNothing() {
    willThrow(new DomainException(PrintingErrorCode.PRINTER_BROKER_REFUSED, "No connection"))
        .given(check)
        .requireWorking(any());

    assertRefused(PrintingErrorCode.PRINTER_BROKER_REFUSED, PLATFORM, SERVER, PASSWORD);

    verify(repository, never()).saveAndFlush(any());
    verifyNoInteractions(events);
  }

  @Test
  void use_sameServerWithoutPassword_testsWithTheSavedOne() {
    saved(SERVER);
    BrokerServer otherTopic =
        new BrokerServer("mqtt.example.com", 8883, true, "coneeko", "replies", "heartbeat");

    brokers.use(LOCATION, FIRST, otherTopic, "");

    ArgumentCaptor<PrintingSettings> tested = ArgumentCaptor.captor();
    verify(check).requireWorking(tested.capture());
    assertThat(tested.getValue().password()).isEqualTo(PASSWORD);
    assertThat(tested.getValue().replyTopic()).isEqualTo("replies");
  }

  /** A saved password is never sent to a server it was not entered for. */
  @Test
  void use_anotherServerWithoutPassword_isRefused_andNothingIsContacted() {
    saved(SERVER);

    assertRefused(
        PrintingErrorCode.PRINTER_BROKER_PASSWORD_REQUIRED,
        FIRST,
        server("elsewhere.example.com"),
        null);

    verifyNoInteractions(check);
  }

  @Test
  void use_firstBrokerWithoutPassword_isRefused() {
    assertRefused(PrintingErrorCode.PRINTER_BROKER_PASSWORD_REQUIRED, PLATFORM, SERVER, null);
  }

  @Test
  void use_savedPasswordThatCannotBeRead_hasToBeEnteredAgain() {
    BrokerPasswords otherKey =
        new BrokerPasswords(ThrowawayKeysets.cipher(ThrowawayKeysets.generate()));
    LocationBroker unreadable =
        new LocationBroker(LOCATION, SERVER, otherKey.encrypt(PASSWORD, LOCATION));
    given(repository.findByLocationId(LOCATION)).willReturn(Optional.of(unreadable));

    assertRefused(PrintingErrorCode.PRINTER_BROKER_PASSWORD_REQUIRED, FIRST, SERVER, null);
  }

  @Test
  void use_passwordTooLong_isRefusedBeforeTheTest() {
    String tooLong = "p".repeat(OwnBrokers.MAX_PASSWORD_LENGTH + 1);

    assertRefused(PlatformErrorCode.VALIDATION_FAILED, PLATFORM, SERVER, tooLong);

    verifyNoInteractions(check);
  }

  @Test
  void use_staleVersion_isRefusedBeforeTheTest() {
    saved(SERVER);

    assertRefused(PlatformErrorCode.PRECONDITION_FAILED, PLATFORM, SERVER, PASSWORD);

    verifyNoInteractions(check);
  }

  @Test
  void use_brokerChangedDuringTheTest_isRefused() {
    given(repository.findByLocationId(LOCATION))
        .willReturn(Optional.empty(), Optional.of(broker(SERVER)));

    assertRefused(PlatformErrorCode.PRECONDITION_FAILED, PLATFORM, SERVER, PASSWORD);

    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  void use_anotherRequestSavingTheFirstBrokerAtTheSameMoment_isStale() {
    given(repository.findByLocationId(LOCATION))
        .willReturn(Optional.empty(), Optional.empty(), Optional.of(broker(SERVER)));
    given(repository.saveAndFlush(any())).willThrow(new DataIntegrityViolationException("unique"));

    assertRefused(PlatformErrorCode.STALE_VERSION, PLATFORM, SERVER, PASSWORD);
  }

  @Test
  void anyCall_forUnknownLocation_isNotFound() {
    UUID unknown = UUID.randomUUID();

    assertThatThrownBy(() -> brokers.get(unknown))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    assertThatThrownBy(() -> brokers.usePlatform(unknown)).isInstanceOf(DomainException.class);
  }

  @Test
  void usePlatform_removesTheBroker_andIsAuditedOnce() {
    final LocationBroker broker = saved(SERVER);

    brokers.usePlatform(LOCATION);
    given(repository.lockByLocationId(LOCATION)).willReturn(Optional.empty());
    brokers.usePlatform(LOCATION);

    // The database refuses to remove a broker that claims still name, so they end first.
    InOrder order = inOrder(claims, repository);
    order.verify(claims).endOnOwnBroker(LOCATION);
    order.verify(repository).delete(broker);
    verify(events).publishEvent(any(AuditEvent.class));
  }

  @Test
  void moveToPrimaryKey_afterRotation_encryptsThePasswordAgain() {
    LocationBroker broker = saved(SERVER);
    given(repository.findAll()).willReturn(List.of(broker));
    SecretCipher rotated = ThrowawayKeysets.cipher(ThrowawayKeysets.rotate(KEYSET));
    BrokerPasswords afterRotation = new BrokerPasswords(rotated);

    assertThat(brokers.moveToPrimaryKey()).isZero();
    assertThat(service(afterRotation).moveToPrimaryKey()).isEqualTo(1);
    assertThat(service(afterRotation).moveToPrimaryKey()).isZero();

    assertThat(rotated.isOnPrimaryKey(broker.getPasswordEncrypted())).isTrue();
    assertThat(afterRotation.decrypt(broker.getPasswordEncrypted(), LOCATION)).isEqualTo(PASSWORD);
    assertThat(broker.server()).isEqualTo(SERVER);
  }

  private void assertRefused(
      ErrorCode code, IfMatch precondition, BrokerServer server, String password) {
    assertThatThrownBy(() -> brokers.use(LOCATION, precondition, server, password))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private LocationBroker saved(BrokerServer server) {
    LocationBroker broker = broker(server);
    given(repository.findByLocationId(LOCATION)).willReturn(Optional.of(broker));
    given(repository.lockByLocationId(LOCATION)).willReturn(Optional.of(broker));
    return broker;
  }

  private LocationBroker broker(BrokerServer server) {
    return new LocationBroker(LOCATION, server, passwords.encrypt(PASSWORD, LOCATION));
  }

  private OwnBrokers service(BrokerPasswords brokerPasswords) {
    return new OwnBrokers(
        repository,
        claims,
        locations,
        brokerPasswords,
        check,
        SETTINGS,
        events,
        mock(PlatformTransactionManager.class));
  }

  private static BrokerServer server(String host) {
    return new BrokerServer(host, 8883, true, "coneeko", "PrintSuccess", "heartbeat");
  }
}
