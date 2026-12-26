package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.location.IntegrationConnectionCheck;
import dev.manish.dishpatch.location.IntegrationConnectionCheck.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.application.IntegrationSettings.Changes;
import dev.manish.dishpatch.location.application.IntegrationSettings.View;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

class IntegrationSettingsTest {

  private static final IntegrationProvider DOORDASH = IntegrationProvider.DOORDASH;
  private static final IfMatch NEW = IfMatch.require("\"0\"");
  private static final String KEYSET = ThrowawayKeysets.generate();
  private static final String SIGNING_SECRET = TestData.secret("", 43);
  private static final String WEBHOOK_VALUE = TestData.secret("Basic ", 40);
  private static final Map<String, String> SETTINGS =
      Map.of("developerId", "dev-12345", "keyId", "key-12345");
  private static final Map<String, String> SECRETS =
      Map.of("signingSecret", SIGNING_SECRET, "webhookAuthorization", WEBHOOK_VALUE);

  private final UUID location = UUID.randomUUID();
  private final LocationRepository locations = mock();
  private final LocationIntegrationRepository integrations = mock();
  private final IntegrationConnectionCheck check = mock();
  private final ApplicationEventPublisher events = mock();

  private IntegrationSettings settings;
  private TenantContext.Scope tenant;

  @BeforeEach
  void setUp() {
    tenant = TenantContext.open(UUID.randomUUID());
    given(locations.existsById(location)).willReturn(true);
    given(check.provider()).willReturn(DOORDASH);
    given(integrations.findByLocationIdAndProvider(location, DOORDASH))
        .willReturn(Optional.empty());
    given(integrations.saveAndFlush(any())).willAnswer(call -> call.getArgument(0));
    settings = settings(ThrowawayKeysets.cipher(KEYSET));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void list_showsEveryProvider_alsoOnesNotConnected() {
    given(integrations.findByLocationId(location)).willReturn(List.of());

    assertThat(settings.list(location)).containsExactly(View.notConnected(DOORDASH));

    LocationIntegration saved = connect(true);
    given(integrations.findByLocationId(location)).willReturn(List.of(saved));
    assertThat(settings.list(location))
        .singleElement()
        .satisfies(view -> {
          assertThat(view.connected()).isTrue();
          assertThat(view.enabled()).isTrue();
          assertThat(view.settings()).isEqualTo(SETTINGS);
        });
  }

  @Test
  void save_encryptsSecretsAndShowsOnlyTheirLastFour() {
    View view = settings.save(location, DOORDASH, NEW, new Changes(SETTINGS, SECRETS, true));

    assertThat(view.version()).isEqualTo(1);
    assertThat(view.secrets())
        .containsEntry("signingSecret", "••••" + SIGNING_SECRET.substring(39))
        .containsEntry("webhookAuthorization", "••••" + WEBHOOK_VALUE.substring(42));
    assertThat(saved().secret("signingSecret"))
        .get()
        .satisfies(stored -> assertThat(stored).doesNotContain(SIGNING_SECRET));
    assertThat(actions()).containsExactly("INTEGRATION_CONNECTED");
  }

  @Test
  void save_partOfIt_keepsTheRest() {
    LocationIntegration existing = connect(false);
    String signingSecret = existing.secret("signingSecret").orElseThrow();
    String replacement = TestData.secret("Basic ", 40);

    View view =
        settings.save(
            location,
            DOORDASH,
            IfMatch.require("\"1\""),
            new Changes(null, Map.of("webhookAuthorization", replacement), null));

    assertThat(view.settings()).isEqualTo(SETTINGS);
    assertThat(view.enabled()).isFalse();
    assertThat(existing.secret("signingSecret")).contains(signingSecret);
    assertThat(view.secrets().get("webhookAuthorization")).endsWith(replacement.substring(42));
    assertThat(actions()).containsExactly("INTEGRATION_CONNECTED", "INTEGRATION_CHANGED");
  }

  @Test
  void save_wrongSecret_isRefusedWithoutRepeatingIt() {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() ->
            settings.save(
                location,
                DOORDASH,
                NEW,
                new Changes(null, Map.of("signingSecret", "too-short-9f3k"), null)))
        .satisfies(refused -> {
          assertThat(refused.code()).isEqualTo(LocationErrorCode.INTEGRATION_SETTING_INVALID);
          assertThat(refused.getBody().getDetail()).doesNotContain("too-short-9f3k");
        });
    verify(integrations, never()).saveAndFlush(any());
    verifyNoInteractions(events);
  }

  @Test
  void save_staleVersionOrUnknownLocation_isRefused() {
    connect(false);

    assertRefused(
        () -> settings.save(location, DOORDASH, NEW, new Changes(null, null, true)),
        PlatformErrorCode.PRECONDITION_FAILED);
    assertRefused(
        () -> settings.save(UUID.randomUUID(), DOORDASH, NEW, new Changes(null, null, null)),
        PlatformErrorCode.NOT_FOUND);
  }

  @Test
  void disconnect_removesItOnce() {
    LocationIntegration existing = connect(true);

    settings.disconnect(location, DOORDASH);

    verify(integrations).delete(existing);
    assertThat(actions()).containsExactly("INTEGRATION_CONNECTED", "INTEGRATION_DISCONNECTED");
    given(integrations.findByLocationIdAndProvider(location, DOORDASH))
        .willReturn(Optional.empty());
    assertRefused(
        () -> settings.disconnect(location, DOORDASH), LocationErrorCode.INTEGRATION_NOT_CONNECTED);
  }

  @Test
  void test_asksTheProviderWithTheDecryptedSecrets() {
    connect(false);
    given(check.check(any())).willReturn(new ConnectionResult(true, "Works"));

    assertThat(settings.test(location, DOORDASH)).isEqualTo(new ConnectionResult(true, "Works"));

    verify(check)
        .check(
            argThat(credentials ->
                credentials.secret("signingSecret").equals(SIGNING_SECRET)
                    && credentials.setting("keyId").equals("key-12345")));
    assertThat(actions()).containsExactly("INTEGRATION_CONNECTED", "INTEGRATION_TESTED");
  }

  @Test
  void test_missingParts_doesNotAskTheProvider() {
    settings.save(location, DOORDASH, NEW, new Changes(SETTINGS, null, null));
    stored(saved());

    assertThat(settings.test(location, DOORDASH).connected()).isFalse();
    verify(check, never()).check(any());
  }

  @Test
  void secretsOfLostKey_showMaskedAndFailTheTest() {
    LocationIntegration existing = connect(true);
    given(integrations.findByLocationId(location)).willReturn(List.of(existing));
    IntegrationSettings withoutTheKey =
        settings(ThrowawayKeysets.cipher(ThrowawayKeysets.generate()));

    assertThat(withoutTheKey.list(location).getFirst().secrets())
        .containsEntry("signingSecret", "••••");
    assertThat(withoutTheKey.test(location, DOORDASH).detail()).contains("Save it again");
    verify(check, never()).check(any());
  }

  @Test
  void moveToPrimaryKey_afterRotation_encryptsAgainOnce() {
    LocationIntegration existing = connect(true);
    given(integrations.findAll()).willReturn(List.of(existing));
    String before = existing.secret("signingSecret").orElseThrow();
    IntegrationSettings rotated =
        settings(ThrowawayKeysets.cipher(ThrowawayKeysets.rotate(KEYSET)));

    assertThat(settings.moveToPrimaryKey()).isZero();
    assertThat(rotated.moveToPrimaryKey()).isEqualTo(1);
    assertThat(existing.secret("signingSecret")).get().isNotEqualTo(before);
    assertThat(rotated.moveToPrimaryKey()).isZero();
  }

  private IntegrationSettings settings(SecretCipher cipher) {
    return new IntegrationSettings(
        locations,
        integrations,
        new IntegrationSecrets(cipher),
        List.of(check),
        events,
        mock(PlatformTransactionManager.class));
  }

  @Test
  void save_nothingYet_connectsNothing() {
    assertRefused(
        () -> settings.save(location, DOORDASH, NEW, new Changes(null, null, false)),
        LocationErrorCode.INTEGRATION_INCOMPLETE);

    verify(integrations, never()).saveAndFlush(any());
    verifyNoInteractions(events);
  }

  @Test
  void auditLog_namesWhatChanged_andNeverItsValue() {
    connect(true);

    ArgumentCaptor<AuditEvent> connected = ArgumentCaptor.captor();
    verify(events).publishEvent(connected.capture());
    assertThat(connected.getValue().detail())
        .isEqualTo("DOORDASH: settings, signingSecret, webhookAuthorization, turned on");
  }

  /** Connects DoorDash completely and lets the repository find it from now on. */
  private LocationIntegration connect(boolean enabled) {
    settings.save(location, DOORDASH, NEW, new Changes(SETTINGS, SECRETS, enabled));
    LocationIntegration integration = saved();
    stored(integration);
    return integration;
  }

  private void stored(LocationIntegration integration) {
    given(integrations.findByLocationIdAndProvider(location, DOORDASH))
        .willReturn(Optional.of(integration));
  }

  private LocationIntegration saved() {
    ArgumentCaptor<LocationIntegration> saved = ArgumentCaptor.captor();
    verify(integrations).saveAndFlush(saved.capture());
    return saved.getValue();
  }

  private List<String> actions() {
    ArgumentCaptor<Object> published = ArgumentCaptor.captor();
    verify(events, atLeastOnce()).publishEvent(published.capture());
    return published.getAllValues().stream()
        .map(AuditEvent.class::cast)
        .map(AuditEvent::action)
        .toList();
  }

  private static void assertRefused(ThrowingCallable call, ErrorCode code) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(call)
        .satisfies(refused -> assertThat(refused.code()).isEqualTo(code));
  }
}
