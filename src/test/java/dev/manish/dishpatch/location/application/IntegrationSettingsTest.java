package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.IntegrationConnectionTest;
import dev.manish.dishpatch.location.IntegrationConnectionTest.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationSettingsChanged;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.application.IntegrationSettings.Changes;
import dev.manish.dishpatch.location.application.IntegrationSettings.View;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.context.ApplicationEventPublisher;

/** Owners' integration settings against stubbed storage and a stubbed provider (KAN-145). */
class IntegrationSettingsTest {

  private static final IntegrationProvider STRIPE = IntegrationProvider.STRIPE;
  private static final String PUBLISHABLE = "pk_test_aaaaaaaaaaaa";
  private static final String LONG_SECRET = "not-a-real-secret-ending-in-wxyz";
  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID LOCATION = UUID.randomUUID();

  private final LocationRepository locations = mock();
  private final LocationIntegrationRepository integrations = mock();
  private final SecretCipher cipher = mock();
  private final IntegrationConnectionTest stripeTest = mock();
  private final List<Object> published = new ArrayList<>();
  private final ApplicationEventPublisher events = published::add;
  private IntegrationSettings settings;
  private TenantContext.Scope tenant;

  @BeforeEach
  void setUp() {
    tenant = TenantContext.open(TENANT);
    when(stripeTest.provider()).thenReturn(STRIPE);
    settings =
        new IntegrationSettings(locations, integrations, cipher, List.of(stripeTest), events);
    when(locations.findById(LOCATION)).thenReturn(Optional.of(mock(Location.class)));
    when(integrations.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    when(cipher.encrypt(anyString(), anyString()))
        .thenAnswer(call -> "enc(" + call.getArgument(0) + "|" + call.getArgument(1) + ")");
    when(cipher.decrypt(anyString(), anyString()))
        .thenAnswer(call -> {
          String ciphertext = call.getArgument(0);
          return ciphertext.substring(4, ciphertext.indexOf('|'));
        });
  }

  @AfterEach
  void closeTenant() {
    tenant.close();
  }

  @Test
  void list_showsEveryProvider_notConnectedAtVersionZero() {
    assertThat(settings.list(LOCATION))
        .containsExactly(new View(LOCATION, STRIPE, false, false, Map.of(), Map.of(), 0));
  }

  @Test
  void connect_encryptsSecretsForTheirPlace_masksThem_andAuditsIt() {
    View view =
        settings.save(
            LOCATION,
            STRIPE,
            IfMatch.require("\"0\""),
            new Changes(
                Map.of("publishableKey", PUBLISHABLE),
                Map.of("secretKey", LONG_SECRET, "webhookSecret", "short"),
                true));

    assertThat(view.connected()).isTrue();
    assertThat(view.enabled()).isTrue();
    assertThat(view.version()).isEqualTo(1);
    assertThat(view.settings()).containsExactlyEntriesOf(Map.of("publishableKey", PUBLISHABLE));
    assertThat(view.secrets())
        .containsEntry("secretKey", "••••wxyz")
        .containsEntry("webhookSecret", "••••");
    verify(cipher)
        .encrypt(
            LONG_SECRET, LocationIntegrations.secretContext(TENANT, LOCATION, STRIPE, "secretKey"));
    assertThat(published)
        .contains(new IntegrationSettingsChanged(LOCATION, STRIPE))
        .anySatisfy(
            event -> assertAudit(event, "INTEGRATION_CONNECTED", AuditEvent.Outcome.SUCCESS));
  }

  @Test
  void change_keepsSecretsNotSent_andChecksTheVersion() {
    LocationIntegration stored = connected(false);
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(stored));

    assertCode(
        () ->
            settings.save(
                LOCATION, STRIPE, IfMatch.require("\"0\""), new Changes(null, null, true)),
        PlatformErrorCode.PRECONDITION_FAILED);
    View view =
        settings.save(LOCATION, STRIPE, IfMatch.require("\"1\""), new Changes(null, null, true));

    assertThat(view.enabled()).isTrue();
    assertThat(view.secrets()).containsKeys("secretKey", "webhookSecret");
    verify(cipher, never()).encrypt(anyString(), anyString());
    assertThat(published)
        .anySatisfy(event -> assertAudit(event, "INTEGRATION_CHANGED", AuditEvent.Outcome.SUCCESS));
  }

  @Test
  void change_canTurnItOff() {
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(connected(true)));

    assertThat(
            settings
                .save(LOCATION, STRIPE, IfMatch.require("*"), new Changes(null, null, false))
                .enabled())
        .isFalse();
  }

  @Test
  void badSecrets_andIncompleteTurnOn_areRefused() {
    assertCode(
        () -> save(new Changes(null, Map.of("password", "x"), null)),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
    assertCode(
        () -> save(new Changes(null, Map.of("secretKey", " "), null)),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
    assertCode(
        () -> save(new Changes(null, Map.of("secretKey", "x".repeat(501)), null)),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
    assertCode(
        () -> save(new Changes(Map.of("publishableKey", PUBLISHABLE), null, true)),
        IntegrationErrorCode.INTEGRATION_INCOMPLETE);
  }

  @Test
  void unknownLocation_isNotFound() {
    UUID unknown = UUID.randomUUID();

    assertCode(() -> settings.list(unknown), PlatformErrorCode.NOT_FOUND);
    assertCode(() -> settings.test(unknown, STRIPE), PlatformErrorCode.NOT_FOUND);
  }

  @Test
  void disconnect_removesIt_andAuditsIt() {
    LocationIntegration stored = connected(true);
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(stored));

    settings.disconnect(LOCATION, STRIPE);

    verify(integrations).delete(stored);
    assertThat(published)
        .contains(new IntegrationSettingsChanged(LOCATION, STRIPE))
        .anySatisfy(
            event -> assertAudit(event, "INTEGRATION_DISCONNECTED", AuditEvent.Outcome.SUCCESS));
  }

  @Test
  void disconnectOrTest_ofNothingSaved_isNotConnected() {
    assertCode(
        () -> settings.disconnect(LOCATION, STRIPE),
        IntegrationErrorCode.INTEGRATION_NOT_CONNECTED);
    assertCode(
        () -> settings.test(LOCATION, STRIPE), IntegrationErrorCode.INTEGRATION_NOT_CONNECTED);
  }

  @Test
  void test_asksTheProviderWithDecryptedSecrets_evenWhileOff_andAuditsTheOutcome() {
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(connected(false)));
    when(stripeTest.test(any())).thenReturn(new ConnectionResult(false, "Stripe said no."));

    ConnectionResult result = settings.test(LOCATION, STRIPE);

    assertThat(result).isEqualTo(new ConnectionResult(false, "Stripe said no."));
    var credentials = org.mockito.ArgumentCaptor.forClass(IntegrationCredentials.class);
    verify(stripeTest).test(credentials.capture());
    assertThat(credentials.getValue().secret("secretKey")).isEqualTo(LONG_SECRET);
    assertThat(published)
        .anySatisfy(event -> assertAudit(event, "INTEGRATION_TESTED", AuditEvent.Outcome.FAILURE));
  }

  @Test
  void test_withSomethingMissing_saysSo_withoutAskingTheProvider() {
    LocationIntegration partial = new LocationIntegration(LOCATION, STRIPE);
    partial.replaceSettings(Map.of("publishableKey", PUBLISHABLE));
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(partial));

    assertThat(settings.test(LOCATION, STRIPE).connected()).isFalse();
    verify(stripeTest, never()).test(any());
  }

  @Test
  void test_withUnreadableSecret_saysToSaveItAgain() {
    LocationIntegration stored = connected(true);
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(stored));
    when(integrations.findByLocationIdOrderByProvider(LOCATION)).thenReturn(List.of(stored));
    doThrow(new IllegalStateException("gone")).when(cipher).decrypt(anyString(), anyString());

    assertThat(settings.test(LOCATION, STRIPE).detail()).contains("Save it again");
    assertThat(settings.list(LOCATION).getFirst().secrets()).containsEntry("secretKey", "••••");
  }

  @Test
  void test_ofProviderWithoutTest_saysItCannotBeTestedYet() {
    IntegrationSettings untested =
        new IntegrationSettings(locations, integrations, cipher, List.of(), events);
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(connected(true)));

    ConnectionResult result = untested.test(LOCATION, STRIPE);

    assertThat(result.connected()).isFalse();
    assertThat(result.detail()).contains("cannot be tested yet");
  }

  @Test
  void test_thatPasses_isAuditedAsSuccess() {
    when(integrations.findByLocationIdAndProvider(LOCATION, STRIPE))
        .thenReturn(Optional.of(connected(true)));
    when(stripeTest.test(any())).thenReturn(new ConnectionResult(true, "OK"));

    assertThat(settings.test(LOCATION, STRIPE).connected()).isTrue();
    assertThat(published)
        .anySatisfy(event -> assertAudit(event, "INTEGRATION_TESTED", AuditEvent.Outcome.SUCCESS));
  }

  private View save(Changes changes) {
    return settings.save(LOCATION, STRIPE, IfMatch.require("*"), changes);
  }

  private static LocationIntegration connected(boolean enabled) {
    LocationIntegration integration = new LocationIntegration(LOCATION, STRIPE);
    integration.replaceSettings(Map.of("publishableKey", PUBLISHABLE));
    integration.putSecret("secretKey", "enc(" + LONG_SECRET + "|ctx)");
    integration.putSecret("webhookSecret", "enc(short|ctx)");
    if (enabled) {
      integration.enable();
    }
    return integration;
  }

  private static void assertAudit(Object event, String action, AuditEvent.Outcome outcome) {
    assertThat(event)
        .isEqualTo(
            new AuditEvent(action, outcome, null, "location-integration", LOCATION + ":STRIPE"));
  }

  private static void assertCode(Executable call, ErrorCode code) {
    assertThatThrownBy(call::execute)
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
