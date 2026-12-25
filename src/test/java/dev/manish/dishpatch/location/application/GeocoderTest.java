package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.GeocodedAddress;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.GeocodedAddressRepository;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocoding;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class GeocoderTest {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
  private static final String KEY = "1 main st, new york";
  private static final Coordinates AT = new Coordinates(40.75, -73.99);

  private final GeocodedAddressRepository stored = mock(GeocodedAddressRepository.class);
  private final GoogleGeocoding google = mock(GoogleGeocoding.class);
  private final GeocodeBudget budget = mock(GeocodeBudget.class);
  private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
  private final Geocoder geocoder = geocoder(TestData.secret("AIza", 35));

  private static String inRequest() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr(TestData.ipv4());
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    return request.getRemoteAddr();
  }

  @AfterEach
  void leaveTheRequest() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void normalize_foldsCaseSpacesAndCompatibilityCharacters() {
    assertThat(Geocoder.normalize("  1 Main\tSt,\n  NEW  York ")).isEqualTo(KEY);
    assertThat(Geocoder.normalize("１ Main St")).isEqualTo("1 main st");
  }

  @Test
  void normalize_refusesBlankAndOverlongAddresses() {
    assertThatThrownBy(() -> Geocoder.normalize("  \t "))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> Geocoder.normalize("a".repeat(501)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(Geocoder.normalize("a".repeat(500))).hasSize(500);
  }

  @Test
  void locate_withoutServerKey_isNotConfigured() {
    assertThatThrownBy(() -> geocoder(" ").locate("1 Main St"))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_NOT_CONFIGURED));
    verify(google, never()).lookUp(any());
  }

  @Test
  void locate_freshStoredAnswer_makesNoCall() {
    given(stored.findByNormalizedAddress(KEY))
        .willReturn(Optional.of(new GeocodedAddress(KEY, Optional.of(AT), NOW.minusSeconds(60))));

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      assertThat(geocoder.locateWithinBudget("1 Main St, New York")).contains(AT);
    }
    verify(google, never()).lookUp(any());
    // A stored answer is free even on the budgeted public path.
    verify(budget, never()).spend(any());
  }

  @Test
  void locate_staleStoredAnswer_isLookedUpAndRefreshed() {
    GeocodedAddress old =
        new GeocodedAddress(KEY, Optional.empty(), NOW.minus(Duration.ofDays(31)));
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.of(old));
    given(google.lookUp(KEY)).willReturn(Optional.of(AT));

    assertThat(geocoder.locate(KEY)).contains(AT);
    assertThat(old.getCoordinates()).contains(AT);
    assertThat(old.getGeocodedAt()).isEqualTo(NOW);
    verify(stored).saveAndFlush(old);
  }

  @Test
  void locate_newAddress_storesTheAnswerFoundOrNot() {
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY)).willReturn(Optional.empty());

    assertThat(geocoder.locate(KEY)).isEmpty();
    verify(stored).saveAndFlush(any(GeocodedAddress.class));
    // Its own transaction, so a checkout that is refused later keeps the answer (KAN-328).
    ArgumentCaptor<TransactionDefinition> own =
        ArgumentCaptor.forClass(TransactionDefinition.class);
    verify(transactions).getTransaction(own.capture());
    assertThat(own.getValue().getPropagationBehavior())
        .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /** Such as while every database connection is in use; Google's answer still counts. */
  @Test
  void locate_answerThatCannotBeStored_isStillTheAnswer() {
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY)).willReturn(Optional.of(AT));
    given(transactions.getTransaction(any()))
        .willThrow(new CannotCreateTransactionException("no connection"));

    assertThat(geocoder.locate(KEY)).contains(AT);
  }

  @Test
  void locate_sameAddressStoredByAnotherRequest_stillAnswers() {
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY)).willReturn(Optional.of(AT));
    willThrow(new DataIntegrityViolationException("duplicate")).given(stored).saveAndFlush(any());

    assertThat(geocoder.locate(KEY)).contains(AT);
  }

  @Test
  void locate_refreshRacingAnotherRefresh_stillAnswers() {
    given(stored.findByNormalizedAddress(KEY))
        .willReturn(
            Optional.of(
                new GeocodedAddress(KEY, Optional.empty(), NOW.minus(Duration.ofDays(40)))));
    given(google.lookUp(KEY)).willReturn(Optional.of(AT));
    willThrow(new ObjectOptimisticLockingFailureException(GeocodedAddress.class, KEY))
        .given(stored)
        .saveAndFlush(any());

    assertThat(geocoder.locate(KEY)).contains(AT);
  }

  @Test
  void locateWithinBudget_spendsTheCurrentRestaurantsBudget_onGoogleCalls() {
    UUID tenant = UUID.randomUUID();
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY)).willReturn(Optional.of(AT));

    try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
      assertThat(geocoder.locateWithinBudget(KEY)).contains(AT);
    }
    verify(budget).spend(tenant);
  }

  @Test
  void locate_forCheckoutAndStaff_neverSpendsTheBudget() {
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY)).willReturn(Optional.of(AT));

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      assertThat(geocoder.locate(KEY)).contains(AT);
    }
    verify(budget, never()).spend(any());
  }

  @Test
  void locate_inRequest_spendsThatClientsBudget_andGivesItBackWhenGoogleFails() {
    String client = inRequest();
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY))
        .willReturn(Optional.of(AT))
        .willThrow(new GoogleGeocoding.MapsUnavailableException("Google Maps refused the request"));

    assertThat(geocoder.locate(KEY)).contains(AT);
    verify(budget).spendForClient(client);
    verify(budget, never()).giveBackToClient(any());

    assertThatThrownBy(() -> geocoder.locate(KEY)).isInstanceOf(DomainException.class);
    verify(budget).giveBackToClient(client);
  }

  @Test
  void locateWithinBudget_budgetExhausted_neverCallsGoogleOrStoresTheAddress() {
    final String client = inRequest();
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    willThrow(
            new DomainException(LocationErrorCode.MAPS_BUDGET_EXHAUSTED, "Today's budget is spent"))
        .given(budget)
        .spend(any());

    try (TenantContext.Scope ignored = TenantContext.open(UUID.randomUUID())) {
      assertThatThrownBy(() -> geocoder.locateWithinBudget(KEY))
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));
    }
    verify(google, never()).lookUp(any());
    verify(stored, never()).saveAndFlush(any());
    // The visitor keeps their lookup, since none was made for them.
    verify(budget).giveBackToClient(client);
  }

  @Test
  void locateWithinBudget_googleFailing_givesTheLookupBack() {
    UUID tenant = UUID.randomUUID();
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY))
        .willThrow(new GoogleGeocoding.MapsUnavailableException("Google Maps refused the request"));

    try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
      assertThatThrownBy(() -> geocoder.locateWithinBudget(KEY))
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_UNAVAILABLE));
    }
    verify(budget).spend(tenant);
    verify(budget).giveBack(tenant);
  }

  @Test
  void locate_googleFailing_isMapsUnavailable() {
    given(stored.findByNormalizedAddress(KEY)).willReturn(Optional.empty());
    given(google.lookUp(KEY))
        .willThrow(new GoogleGeocoding.MapsUnavailableException("Google Maps refused the request"));

    assertThatThrownBy(() -> geocoder.locate(KEY))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_UNAVAILABLE));
    verify(stored, never()).saveAndFlush(any());
  }

  private Geocoder geocoder(String serverKey) {
    return new Geocoder(
        stored,
        google,
        budget,
        new MapsProperties(serverKey, null, Duration.ofDays(30), 1000, 10000, 100),
        Clock.fixed(NOW, ZoneOffset.UTC),
        transactions);
  }
}
