package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.notification.OfferEmails;
import dev.manish.dishpatch.notification.OfferEmails.Gift;
import dev.manish.dishpatch.notification.OfferEmails.Offer;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.mail.internet.MimeMessage;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Guests choose over real HTTP whether a restaurant may email them offers (KAN-514): at checkout
 * with and without an account, in the account, and by the links in an offer.
 */
class OfferConsentE2eIT extends TillE2eTest {

  private static final String PREFERENCES = "/api/v1/me/email-preferences";

  @Autowired private OfferEmails offers;

  @BeforeEach
  void takeCash() {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              CheckoutE2eIT.takeCash(locations.findById(location).orElseThrow());
              return null;
            }));
  }

  @Test
  void tickAtCheckout_countsForThatAddress_untilTheGuestStops_andOrderEmailsGoOn() {
    String email = newEmail();
    order(browser(tenant), email, null);
    order(browser(tenant), email, false);
    settled();
    assertThat(wants(tenant, email)).isFalse();

    order(browser(tenant), email.toUpperCase(Locale.ROOT), true);
    awaitWants(email);
    assertThat(readers()).isEqualTo(1);
    Tenant elsewhere = newTenant();
    assertThat(wants(elsewhere, email)).isFalse();

    MimeMessage offer = send(email);
    assertThat(Mailbox.text(offer))
        .contains("This is an advertisement from " + tenant.getName())
        .contains("1 Main St, New York, NY 10001")
        .contains("SWEET123")
        .contains("20% off your next order");
    assertThat(Mailbox.html(offer)).contains("Stop these emails", "1 Main St, New York, NY 10001");
    // Gmail posts this form without cookies, without our header and without an account.
    oneClick(offer, elsewhere).expectStatus().isNotFound();
    assertThat(wants(tenant, email)).isTrue();
    for (int press = 0; press < 2; press++) {
      oneClick(offer, tenant)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.wanted")
          .isEqualTo(false);
    }
    assertThat(wants(tenant, email)).isFalse();
    assertThat(readers()).isZero();
    assertThat(sendNow(email)).isFalse();

    // Ordering again without the tick is no new yes, and the order's own email still comes.
    String number = order(browser(tenant), email, false);
    mailbox().await("Your order %s is placed".formatted(number), email);
    settled();
    assertThat(wants(tenant, email)).isFalse();

    order(browser(tenant), email, true);
    awaitWants(email);
  }

  @Test
  void linkInAnOffer_stopsAndUndoes_withoutSignIn() {
    String email = newEmail();
    order(browser(tenant), email, true);
    awaitWants(email);
    String token = Mailbox.find(TOKEN_PARAM, Mailbox.text(send(email)));
    String later = Mailbox.find(TOKEN_PARAM, Mailbox.text(send(email)));
    ApiSession guest = browser(tenant);

    String masked =
        json(guest.post(link(token, "stop"), null).expectStatus().isOk()).get("email").asString();
    assertThat(masked).doesNotContain(email).contains("*");
    assertThat(wants(tenant, email)).isFalse();
    guest.post(link(token, "restart"), null).expectStatus().isOk();
    assertThat(wants(tenant, email)).isTrue();
    guest.post(link(later, "stop"), null).expectStatus().isOk();
    assertThat(wants(tenant, email)).isFalse();
    guest.post(link("made-up", "stop"), null).expectStatus().isNotFound();
    guest.post(link("made-up", "restart"), null).expectStatus().isNotFound();
  }

  @Test
  void accountMadeLater_takesTheChoiceOver_andChangesIt() {
    String email = newEmail();
    order(browser(tenant), email, true);
    awaitWants(email);
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);

    assertThat(read(customer, PREFERENCES).get("marketingEmails").asBoolean()).isTrue();
    choose(customer, Map.of("orderUpdates", true, "marketingEmails", false));
    assertThat(wants(tenant, email)).isFalse();

    // Signed in, the box at checkout counts for the account's address.
    Map<String, Object> order = cash(null, true);
    place(customer, order).expectStatus().isCreated();
    awaitWants(email);
    assertThat(read(customer, PREFERENCES).get("marketingEmails").asBoolean()).isTrue();
    // Their other choice alone leaves this one as it is.
    choose(customer, Map.of("orderUpdates", false));
    assertThat(wants(tenant, email)).isTrue();
  }

  @Test
  void accountWithAnUnconfirmedAddress_neitherSeesNorChangesItsChoice() {
    String email = newEmail();
    order(browser(tenant), email, true);
    awaitWants(email);
    schemaOwner
        .jdbc()
        .sql("update users set email_verified_at = null where id = :id")
        .param("id", saveUser(tenant, email, Role.CUSTOMER).getId())
        .update();
    ApiSession stranger = browser(tenant);
    stranger.signIn(email, PASSWORD);

    assertThat(read(stranger, PREFERENCES).has("marketingEmails")).isFalse();
    refused(
        stranger.send(
            HttpMethod.PUT,
            PREFERENCES,
            Map.of("orderUpdates", false, "marketingEmails", false),
            headers -> {}),
        403,
        "EMAIL_NOT_VERIFIED");
    choose(stranger, Map.of("orderUpdates", false));
    assertThat(wants(tenant, email)).isTrue();
  }

  private void choose(ApiSession customer, Map<String, Object> choice) {
    customer.send(HttpMethod.PUT, PREFERENCES, choice, headers -> {}).expectStatus().isOk();
  }

  private String order(ApiSession guest, String email, Boolean offersByEmail) {
    return json(place(guest, cash(email, offersByEmail)).expectStatus().isCreated())
        .get("orderNumber")
        .asString();
  }

  private ResponseSpec place(ApiSession guest, Map<String, Object> order) {
    return guest.send(
        HttpMethod.POST,
        "/api/v1/locations/%s/orders".formatted(location),
        order,
        headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()));
  }

  private Map<String, Object> cash(String email, Boolean offersByEmail) {
    Map<String, Object> order =
        new HashMap<>(
            Map.of(
                "fulfillment", "PICKUP",
                "paymentMethod", "CASH_ON_PICKUP",
                "tip", "0.00",
                "lines", List.of(Map.of("itemId", menu.burgerId(), "quantity", 1))));
    Map<String, Object> guest = new HashMap<>(Map.of("name", "Asha", "phone", "+12125550123"));
    Optional.ofNullable(email).ifPresent(address -> guest.put("email", address));
    order.put("guest", guest);
    if (email == null) {
      order.remove("guest");
    }
    Optional.ofNullable(offersByEmail).ifPresent(wanted -> order.put("offersByEmail", wanted));
    return order;
  }

  private MimeMessage send(String email) {
    final long before = mailbox().count("A sweet one", email);
    assertThat(sendNow(email)).isTrue();
    Awaitility.await().until(() -> mailbox().count("A sweet one", email) > before);
    return mailbox().await("A sweet one", email);
  }

  private boolean sendNow(String email) {
    return TwoTenants.as(
        tenant,
        () ->
            offers.send(
                email,
                new Offer(
                    location,
                    "A sweet one",
                    "Come by.",
                    new Gift(
                        "20% off your next order",
                        Optional.empty(), "SWEET123", Instant.now().plus(Duration.ofDays(3))))));
  }

  /** What a mail program sends when somebody presses its own "Unsubscribe" (RFC 8058). */
  private ResponseSpec oneClick(MimeMessage offer, Tenant at) {
    assertThat(header(offer, "List-Unsubscribe-Post")).isEqualTo("List-Unsubscribe=One-Click");
    String link = header(offer, "List-Unsubscribe").replaceAll("[<>\\s]", "");
    return client
        .post()
        .uri(URI.create(link).getRawPath())
        .header(TenantFilter.HEADER, at.getSlug())
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body("List-Unsubscribe=One-Click")
        .exchange();
  }

  static String header(MimeMessage message, String name) {
    try {
      return message.getHeader(name, null);
    } catch (jakarta.mail.MessagingException e) {
      throw new IllegalStateException(e);
    }
  }

  private long readers() {
    return read(owner, "/api/v1/admin/automatic-emails").get("readers").asLong();
  }

  private boolean wants(Tenant at, String email) {
    return TwoTenants.as(at, () -> offers.wanted(email));
  }

  private void awaitWants(String email) {
    Awaitility.await().until(() -> wants(tenant, email));
  }

  /** Waits until the order module's background work for this restaurant is through. */
  private void settled() {
    Awaitility.await()
        .until(() ->
            schemaOwner
                    .jdbc()
                    .sql(
                        "select count(*) from scheduled_tasks"
                            + " where task_name = 'notification-offer-consent'")
                    .query(Long.class)
                    .single()
                == 0);
  }

  private static String link(String token, String act) {
    return "/api/v1/offer-emails/links/%s/%s".formatted(token, act);
  }
}
