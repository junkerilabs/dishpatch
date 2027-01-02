package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static dev.manish.dishpatch.support.Mailbox.html;
import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.web.MaskedContact;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gift cards that guests buy on the website (KAN-500), over real HTTP and SMTP with Stripe's API
 * stubbed: one payment makes one card, its code reaches only whom it is for, and the money can go
 * back.
 */
class GiftCardShopE2eIT extends ApiE2eTest {

  private static final Pattern CODE = Pattern.compile("((?:[2-9A-Z]{4}-){3}[2-9A-Z]{4})");

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;
  private ApiSession guest;
  private String buyer;

  @BeforeEach
  void sellCardsOnTheWebsite() {
    tenant = newTenant();
    location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    guest = browser(tenant);
    buyer = newEmail();
    sellOnline(true);
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void offer_isThereOnceAnOwnerSwitchesItOn_whereCardsAreTaken() {
    JsonNode offer = read(guest, at("/gift-card-offer"));
    assertThat(offer.get("sold").asBoolean()).isTrue();
    assertThat(offer.get("currency").asString()).isEqualTo("USD");
    assertThat(offer.get("least").asString()).isEqualTo("5.00");
    assertThat(offer.get("most").asString()).isEqualTo("500.00");
    JsonNode unconnected =
        read(
            guest,
            "/api/v1/locations/%s/gift-card-offer"
                .formatted(stripeAccounts.saveUnconnectedLocation(tenant)));
    assertThat(unconnected.get("sold").asBoolean()).isFalse();

    sellOnline(false);
    assertThat(read(guest, at("/gift-card-offer")).get("sold").asBoolean()).isFalse();
    refused(guest.post(at("/gift-card-purchases"), bought("25.00")), "GIFT_CARDS_NOT_SOLD");
  }

  @Test
  void onePayment_makesOneCard_andItsCodeReachesOnlyWhomItIsFor() {
    String friend = newEmail();
    Map<String, Object> gift = bought("50.00");
    gift.put(
        "recipient", Map.of("name", "Anna", "email", friend, "message", "Enjoy the <b>momo</b>"));
    Bought bought = buy(gift, 5000);

    assertThat(standing(bought).get("status").asString()).isEqualTo("REQUIRES_PAYMENT_METHOD");
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))
            .withRequestBody(containing("amount=5000"))
            // A bank payment could still fail after the card was spent.
            .withRequestBody(containing("allowed_payment_method_types[0]=card"))
            .withRequestBody(containing(bought.purchase())));
    String paid = succeeded(bought, 5000);
    // Stripe tells it twice.
    StripeStub.deliverFrom(guest, location, event("payment_intent.succeeded", paid))
        .expectStatus()
        .isOk();
    StripeStub.deliverFrom(guest, location, event("payment_intent.succeeded", paid))
        .expectStatus()
        .isOk();

    MimeMessage sent = mailbox().await("Sam sent you a gift card for Main Street", friend);
    assertThat(html(sent)).contains("&lt;b&gt;momo").doesNotContain("<b>momo");
    String card = text(sent);
    assertThat(card).contains("Hi Anna", "$50.00", "never expires", "Enjoy the <b>momo</b>");
    String code = Mailbox.find(CODE, card);
    String receipt = text(mailbox().await("Your receipt for a gift card for Main Street", buyer));
    assertThat(receipt).contains("$50.00", friend).doesNotContain(code);
    JsonNode after = standing(bought);
    assertThat(after.get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(after.get("sentTo").asString()).isEqualTo(MaskedContact.email(friend));
    assertThat(after.toString()).doesNotContain(code);

    JsonNode balance =
        json(
            guest
                .post("/api/v1/gift-cards/balance", Map.of("code", code.toLowerCase()))
                .expectStatus()
                .isOk());
    assertThat(balance.get("balance").asString()).isEqualTo("50.00");
    JsonNode cards = read(owner, "/api/v1/gift-cards").get("content");
    assertThat(cards).hasSize(1);
    JsonNode detail = read(owner, "/api/v1/gift-cards/" + cards.get(0).get("id").asString());
    assertThat(detail.get("entries").get(0).get("way").asString()).isEqualTo("ONLINE");
    assertThat(detail.get("purchase").get("recipientEmail").asString()).isEqualTo(friend);
  }

  @Test
  void pageThatAsks_getsTheCardWithoutAnyWebhook_andAnUnknownCodeSaysSo() {
    Bought bought = buy(bought("25.00"), 2500);
    stubRead(bought, "succeeded", 2500);

    assertThat(standing(bought).get("status").asString()).isEqualTo("SUCCEEDED");
    assertThat(standing(bought).get("sentTo").asString()).isEqualTo(MaskedContact.email(buyer));

    assertThat(text(mailbox().await("Your gift card for Main Street", buyer)))
        .contains("Here is your gift card", "$25.00");
    assertThat(read(owner, "/api/v1/gift-cards").get("content")).hasSize(1);
    guest
        .post("/api/v1/gift-cards/balance", Map.of("code", "AAAA-BBBB-CCCC-DDDD"))
        .expectStatus()
        .isNotFound();
    guest
        .get("/api/v1/gift-card-purchases/%s".formatted(UUID.randomUUID()))
        .expectStatus()
        .isNotFound();
  }

  @Test
  void paymentOfAnotherAmount_makesNoCard() {
    Bought bought = buy(bought("50.00"), 5000);
    stubRead(bought, "succeeded", 500);

    standing(bought);

    assertThat(read(owner, "/api/v1/gift-cards").get("content")).isEmpty();
  }

  @Test
  void managersGiveTheRestBack_once_andSendTheCodeAgain() {
    Bought bought = buy(bought("40.00"), 4000);
    stubRead(bought, "succeeded", 4000);
    standing(bought);
    final String first =
        Mailbox.find(CODE, text(mailbox().await("Your gift card for Main Street", buyer)));
    String card =
        "/api/v1/gift-cards/"
            + read(owner, "/api/v1/gift-cards").get("content").get(0).get("id").asString();
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                answer(
                    """
                    {"id":"re_%s","object":"refund","amount":4000,"currency":"usd",\
                    "status":"succeeded"}\
                    """
                        .formatted(TestData.hex(24)))));

    owner.post(card + "/emails", Map.of()).expectStatus().isNoContent();
    JsonNode back = json(owner.post(card + "/online-refund", Map.of()).expectStatus().isCreated());
    assertThat(back.get("amount").asString()).isEqualTo("40.00");
    refused(owner.post(card + "/online-refund", Map.of()), "GIFT_CARD_EMPTY");

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            stripeApi.verify(
                1,
                postRequestedFor(urlPathEqualTo("/v1/refunds"))
                    .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))
                    .withRequestBody(containing("payment_intent=" + bought.intent()))
                    .withRequestBody(containing("amount=4000"))));
    JsonNode balance =
        json(guest.post("/api/v1/gift-cards/balance", Map.of("code", first)).expectStatus().isOk());
    assertThat(balance.get("balance").asString()).isEqualTo("0.00");
    assertThat(read(owner, card).get("purchase").get("refundable").asString()).isEqualTo("0.00");
  }

  @Test
  void disputedPayment_stopsTheCard() {
    Bought bought = buy(bought("50.00"), 5000);
    stubRead(bought, "succeeded", 5000);
    standing(bought);

    StripeStub.deliverFrom(
            guest,
            location,
            event(
                "charge.dispute.created",
                """
                {"id":"dp_%s","object":"dispute","payment_intent":"%s","charge":"ch_%s",\
                "amount":5000,"currency":"usd","reason":"fraudulent","status":"needs_response"}\
                """
                    .formatted(TestData.hex(24), bought.intent(), TestData.hex(24))))
        .expectStatus()
        .isOk();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(
                    read(owner, "/api/v1/gift-cards")
                        .get("content")
                        .get(0)
                        .get("blocked")
                        .asBoolean())
                .isTrue());
  }

  @Test
  void purchaseThatMakesNoSense_isRefused() {
    for (String amount : new String[] {"4.99", "500.01"}) {
      refused(guest.post(at("/gift-card-purchases"), bought(amount)), "GIFT_CARD_AMOUNT_INVALID");
    }
    Map<String, Object> nowhere = bought("20.00");
    nowhere.put("recipient", Map.of("name", "Anna", "email", "nowhere"));
    guest.post(at("/gift-card-purchases"), nowhere).expectStatus().isBadRequest();
  }

  @Test
  void purchaseSentTwiceWithItsKey_startsOnePayment() {
    Map<String, Object> body = bought("50.00");
    String key = UUID.randomUUID().toString();
    Bought first = buy(body, 5000, key);
    stubRead(first, "requires_payment_method", 5000);

    JsonNode again =
        json(guest.send(HttpMethod.POST, at("/gift-card-purchases"), body, keyed(key)));

    assertThat(again.get("purchaseId").asString()).isEqualTo(first.purchase());
    assertThat(again.get("clientSecret").asString()).startsWith(first.intent());
    stripeApi.verify(1, postRequestedFor(urlPathEqualTo("/v1/payment_intents")));
    refused(
        guest.send(HttpMethod.POST, at("/gift-card-purchases"), bought("60.00"), keyed(key)),
        "IDEMPOTENCY_KEY_REUSED");
    guest
        .send(HttpMethod.POST, at("/gift-card-purchases"), body, keyed("short"))
        .expectStatus()
        .isBadRequest();
  }

  private static Consumer<HttpHeaders> keyed(String key) {
    return headers -> headers.set("Idempotency-Key", key);
  }

  private Map<String, Object> bought(String amount) {
    return new HashMap<>(Map.of("amount", amount, "name", "Sam", "email", buyer));
  }

  private Bought buy(Map<String, Object> body, long cents) {
    return buy(body, cents, UUID.randomUUID().toString());
  }

  private Bought buy(Map<String, Object> body, long cents, String key) {
    String intent = "pi_%s".formatted(TestData.hex(24));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(answer(intent(intent, "requires_payment_method", cents, "{}"))));
    JsonNode started =
        json(
            guest
                .send(HttpMethod.POST, at("/gift-card-purchases"), body, keyed(key))
                .expectStatus()
                .isCreated());
    assertThat(started.get("clientSecret").asString()).startsWith(intent);
    assertThat(started.get("stripeAccount").asString()).isEqualTo(StripeStub.accountId(location));
    Bought bought = new Bought(started.get("purchaseId").asString(), intent);
    stubRead(bought, "requires_payment_method", cents);
    return bought;
  }

  private void stubRead(Bought bought, String status, long cents) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(bought.intent())))
            .willReturn(answer(intent(bought.intent(), status, cents, metadata(bought)))));
  }

  private String succeeded(Bought bought, long cents) {
    return intent(bought.intent(), "succeeded", cents, metadata(bought));
  }

  private String metadata(Bought bought) {
    String text =
        """
        {"tenantId":"%s","giftCardPurchaseId":"%s","locationId":"%s"}\
        """;
    return text.formatted(tenant.getId(), bought.purchase(), location);
  }

  private static String intent(String id, String status, long cents, String metadata) {
    String text =
        """
        {"id":"%1$s","object":"payment_intent","amount":%2$d,"currency":"usd","status":"%3$s",\
        "client_secret":"%1$s_secret_e2e","metadata":%4$s}\
        """;
    return text.formatted(id, cents, status, metadata);
  }

  private static String event(String type, String object) {
    String text =
        """
        {"id":"evt_%s","object":"event","type":"%s","data":{"object":%s}}\
        """;
    return text.formatted(TestData.hex(24), type, object);
  }

  private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder answer(
      String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private void sellOnline(boolean sold) {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/gift-cards/settings",
            Map.of("soldOnline", sold),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private JsonNode standing(Bought bought) {
    return read(guest, "/api/v1/gift-card-purchases/" + bought.purchase());
  }

  private String at(String path) {
    return "/api/v1/locations/%s%s".formatted(location, path);
  }

  private static JsonNode read(ApiSession by, String path) {
    return json(by.get(path).expectStatus().isOk());
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared()
        .readTree(response.expectBody(String.class).returnResult().getResponseBody());
  }

  private static void refused(ResponseSpec response, String code) {
    response.expectStatus().isEqualTo(422).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  /** A purchase, and Stripe's payment for it. */
  private record Bought(String purchase, String intent) {}
}
