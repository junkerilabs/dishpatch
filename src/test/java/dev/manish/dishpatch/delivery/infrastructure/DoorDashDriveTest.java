package dev.manish.dishpatch.delivery.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.jsonResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import dev.manish.dishpatch.delivery.domain.DeliveryJob;
import dev.manish.dishpatch.delivery.domain.DeliveryReport;
import dev.manish.dishpatch.delivery.infrastructure.DoorDashException.Refusal;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * The Drive client against DoorDash's documented requests and answers, served by a stub: DoorDash's
 * public API reference is the contract, since there is no account to record a real answer with.
 */
class DoorDashDriveTest {

  private static final Instant NOW = Instant.parse("2026-12-26T18:00:00Z");
  private static final String ID = "3f0c2a5e-9f54-4c56-8a6e-0d6f3a1b2c3d";
  private static final String DEVELOPER_ID = UUID.randomUUID().toString();
  private static final String KEY_ID = UUID.randomUUID().toString();
  private static final String SIGNING_SECRET = TestData.secret("", 43);

  /** A booked delivery as the API reference shows it, with fields Dishpatch does not use. */
  private static final String DELIVERY =
      """
      {"external_delivery_id": "%s", "locale": "en-US", "order_fulfillment_method": "standard",
       "pickup_address": "901 Market Street 6th Floor San Francisco, CA 94103",
       "order_value": 1999, "currency": "USD", "delivery_status": "%s", "fee": 975, "tax": 520,
       "tip": 599, "support_reference": "1343593362",
       "tracking_url": "https://doordash.com/drive/portal/track/53904a0b",
       "pickup_time_estimated": "2026-12-26T18:32:06.123456Z",
       "dropoff_time_estimated": "2026-12-26T18:56:06Z", "contactless_dropoff": false}
      """;

  private static final WireMockServer SERVER =
      new WireMockServer(WireMockConfiguration.options().dynamicPort().http2PlainDisabled(true));

  private final IntegrationCredentials credentials =
      new IntegrationCredentials(
          UUID.randomUUID(),
          IntegrationProvider.DOORDASH,
          Map.of("developerId", DEVELOPER_ID, "keyId", KEY_ID),
          Map.of("signingSecret", SIGNING_SECRET));

  private final DoorDashDrive doorDash =
      new DoorDashDrive(
          HttpServiceProxyFactory.builderFor(
                  RestClientAdapter.create(
                      RestClient.builder()
                          .baseUrl(SERVER.baseUrl())
                          .requestFactory(new JdkClientHttpRequestFactory())
                          .build()))
              .build()
              .createClient(DoorDashClient.class),
          new DoorDashTokens(Clock.fixed(NOW, ZoneOffset.UTC)));

  @BeforeAll
  static void start() {
    SERVER.start();
  }

  @AfterAll
  static void stop() {
    SERVER.stop();
  }

  @AfterEach
  void reset() {
    SERVER.resetAll();
  }

  @Test
  void create_sendsTheDeliveryInCentsAndReadsTheBooking() {
    SERVER.stubFor(
        post(urlEqualTo("/drive/v2/deliveries"))
            .willReturn(okJson(DELIVERY.formatted(ID, "created"))));

    DeliveryReport booked = doorDash.create(credentials, job("Ring twice", Optional.of(NOW)));

    assertThat(booked.status()).contains(DeliveryStatus.WAITING_FOR_DRIVER);
    assertThat(booked.fee()).contains(975L);
    assertThat(booked.tip()).contains(599L);
    assertThat(booked.trackingUrl()).contains("https://doordash.com/drive/portal/track/53904a0b");
    assertThat(booked.supportReference()).contains("1343593362");
    assertThat(booked.pickupAt()).contains(Instant.parse("2026-12-26T18:32:06.123456Z"));
    assertThat(booked.dropoffAt()).contains(Instant.parse("2026-12-26T18:56:06Z"));
    assertThat(booked.cancellationReason()).isEmpty();
    SERVER.verify(
        postRequestedFor(urlEqualTo("/drive/v2/deliveries"))
            .withRequestBody(
                equalToJson(
                    """
                    {"external_delivery_id": "%s", "pickup_address": "1 Main St, Boston",
                     "pickup_business_name": "Momo House", "pickup_phone_number": "+16175550100",
                     "pickup_reference_tag": "MH-12", "dropoff_address": "2 Elm St, Boston",
                     "dropoff_phone_number": "+16175550123", "dropoff_contact_given_name": "Ana",
                     "dropoff_instructions": "Ring twice", "order_value": 2150, "tip": 300,
                     "pickup_time": "2026-12-26T18:00:00Z",
                     "items": [{"name": "Momo", "quantity": 2}]}
                    """
                        .formatted(ID))));
  }

  @Test
  void create_signsWithTheLocationsOwnKey() throws Exception {
    SERVER.stubFor(any(anyUrl()).willReturn(okJson(DELIVERY.formatted(ID, "created"))));

    doorDash.create(credentials, job("", Optional.empty()));

    String header =
        SERVER.getAllServeEvents().getFirst().getRequest().getHeader(HttpHeaders.AUTHORIZATION);
    assertThat(header).startsWith("Bearer ");
    SignedJWT token = SignedJWT.parse(header.substring("Bearer ".length()));
    assertThat(token.verify(new MACVerifier(Base64.getUrlDecoder().decode(SIGNING_SECRET))))
        .isTrue();
    assertThat(token.getHeader().toJSONObject())
        .containsEntry("alg", "HS256")
        .containsEntry("typ", "JWT")
        .containsEntry("dd-ver", "DD-JWT-V1");
    assertThat(token.getJWTClaimsSet().getAudience()).containsExactly("doordash");
    assertThat(token.getJWTClaimsSet().getIssuer()).isEqualTo(DEVELOPER_ID);
    assertThat(token.getJWTClaimsSet().getStringClaim("kid")).isEqualTo(KEY_ID);
    assertThat(token.getJWTClaimsSet().getIssueTime()).isEqualTo(Date.from(NOW));
    assertThat(token.getJWTClaimsSet().getExpirationTime())
        .isEqualTo(Date.from(NOW.plusSeconds(300)));
  }

  /** The guide shows amounts as text in one place, and a booking must not hang on one. */
  @ParameterizedTest
  @CsvSource({"'\"975\"', 975", "null, ", "-1, "})
  void amountInAnotherForm_keepsTheBookingReadable(String fee, Long read) {
    SERVER.stubFor(
        post(urlEqualTo("/drive/v2/deliveries"))
            .willReturn(
                okJson(
                    "{\"delivery_status\": \"created\", \"fee\": %s, \"tip\": \"600\"}"
                        .formatted(fee))));

    DeliveryReport booked = doorDash.create(credentials, job("", Optional.empty()));

    assertThat(booked.status()).contains(DeliveryStatus.WAITING_FOR_DRIVER);
    assertThat(booked.fee()).isEqualTo(Optional.ofNullable(read));
    assertThat(booked.tip()).contains(600L);
  }

  @Test
  void quote_readsTheFeeAndNoStatus() {
    SERVER.stubFor(
        post(urlEqualTo("/drive/v2/quotes")).willReturn(okJson(DELIVERY.formatted(ID, "quote"))));

    DeliveryReport quote = doorDash.quote(credentials, job("", Optional.empty()));

    assertThat(quote.fee()).contains(975L);
    assertThat(quote.status()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "created, WAITING_FOR_DRIVER",
    "confirmed, DRIVER_ASSIGNED",
    "enroute_to_pickup, DRIVER_ASSIGNED",
    "arrived_at_pickup, DRIVER_AT_PICKUP",
    "picked_up, PICKED_UP",
    "enroute_to_dropoff, PICKED_UP",
    "arrived_at_dropoff, DRIVER_AT_DROPOFF",
    "delivered, DELIVERED",
    "cancelled, CANCELLED"
  })
  void find_readsEveryDocumentedStatus(String theirs, DeliveryStatus ours) {
    SERVER.stubFor(
        get(urlEqualTo("/drive/v2/deliveries/" + ID))
            .willReturn(okJson(DELIVERY.formatted(ID, theirs))));

    assertThat(doorDash.find(credentials, ID))
        .get()
        .extracting(DeliveryReport::status)
        .isEqualTo(Optional.of(ours));
  }

  @Test
  void find_unknownDelivery_isEmpty() {
    SERVER.stubFor(
        any(anyUrl())
            .willReturn(
                jsonResponse("{\"code\":\"unknown_delivery_id\",\"message\":\"No\"}", 404)));

    assertThat(doorDash.find(credentials, ID)).isEmpty();
  }

  @Test
  void cancel_asksForThatDelivery() {
    SERVER.stubFor(
        put(urlEqualTo("/drive/v2/deliveries/%s/cancel".formatted(ID)))
            .willReturn(
                okJson(
                    """
                    {"external_delivery_id": "%s", "delivery_status": "cancelled",
                     "cancellation_reason": "cancelled_by_creator"}
                    """
                        .formatted(ID))));

    DeliveryReport cancelled = doorDash.cancel(credentials, ID);

    assertThat(cancelled.status()).contains(DeliveryStatus.CANCELLED);
    assertThat(cancelled.cancellationReason()).contains("cancelled_by_creator");
  }

  @ParameterizedTest
  @CsvSource({
    "400, INVALID",
    "401, CREDENTIALS",
    "403, CREDENTIALS",
    "409, CONFLICT",
    "418, INVALID",
    "422, NOT_DELIVERABLE"
  })
  void refusals_areNamed_withDoorDashsExplanationOnlyForStaff(int status, Refusal refusal) {
    SERVER.stubFor(
        any(anyUrl())
            .willReturn(
                jsonResponse(
                    "{\"code\":\"some_code\",\"message\":\"Too far from 2 Elm St\",\"extra\":1}",
                    status)));

    assertThatExceptionOfType(DoorDashException.Refused.class)
        .isThrownBy(() -> doorDash.create(credentials, job("", Optional.empty())))
        .satisfies(refused -> {
          assertThat(refused.refusal()).isEqualTo(refusal);
          assertThat(refused.detail()).isEqualTo("Too far from 2 Elm St");
          assertThat(refused.getMessage()).doesNotContain("Elm");
        });
  }

  @Test
  void validationErrors_nameTheWrongFields() {
    SERVER.stubFor(
        any(anyUrl())
            .willReturn(
                jsonResponse(
                    """
                    {"code": "validation_error", "message": "Validation Failed",
                     "field_errors": [{"field": "tip", "error": "out of range"},
                                      {"field": "dropoff_address", "error": "is required"}]}
                    """,
                    400)));

    assertThatExceptionOfType(DoorDashException.Refused.class)
        .isThrownBy(() -> doorDash.create(credentials, job("", Optional.empty())))
        .satisfies(refused ->
            assertThat(refused.detail())
                .isEqualTo("tip: out of range; dropoff_address: is required"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "<html>Bad gateway</html>"})
  void refusalInAnotherForm_hasNoDetail(String body) {
    SERVER.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("Content-Type", "text/html")
                    .withBody(body)));

    assertThatExceptionOfType(DoorDashException.Refused.class)
        .isThrownBy(() -> doorDash.cancel(credentials, ID))
        .satisfies(refused -> assertThat(refused.detail()).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 500, 503})
  void busyAndBrokenAnswers_canBeTriedAgain(int status) {
    SERVER.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(status)));

    assertThatExceptionOfType(DoorDashException.Unavailable.class)
        .isThrownBy(() -> doorDash.create(credentials, job("", Optional.empty())))
        .withMessageContaining(String.valueOf(status));
  }

  @Test
  void lostConnection_canBeTriedAgain() {
    SERVER.stubFor(any(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

    assertThatExceptionOfType(DoorDashException.Unavailable.class)
        .isThrownBy(() -> doorDash.find(credentials, ID))
        .withMessage("DoorDash could not be reached");
  }

  @Test
  void unreadableAnswer_canBeTriedAgain() {
    SERVER.stubFor(any(anyUrl()).willReturn(okJson("{\"fee\": \"not a number\"}")));

    assertThatExceptionOfType(DoorDashException.Unavailable.class)
        .isThrownBy(() -> doorDash.find(credentials, ID))
        .withMessage("DoorDash's answer could not be read");
  }

  private static DeliveryJob job(String instructions, Optional<Instant> readyAt) {
    return new DeliveryJob(
        ID,
        "MH-12",
        new DeliveryJob.Stop("Momo House", "1 Main St, Boston", "+16175550100"),
        new DeliveryJob.Stop("Ana", "2 Elm St, Boston", "+16175550123"),
        instructions,
        Money.of("21.50", "USD"),
        Money.of("3.00", "USD"),
        readyAt,
        List.of(new DeliveryJob.Item("Momo", 2)));
  }
}
