package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A customer's own account over real HTTP (KAN-69): the phone number, the choice about offers, a
 * copy of everything the restaurant holds about them, and deleting the account.
 */
class AccountSettingsE2eIT extends ApiE2eTest {

  private static final String PROFILE = "/api/v1/me";
  private static final String PREFERENCES = PROFILE + "/email-preferences";
  private static final String EXPORT = PROFILE + "/export";
  private static final String DELETION = PROFILE + "/deletion";
  private static final String PHONE = "+14155550100";
  private static final String WRITTEN = "Written by the customer";
  private static final String TRACKING = "https://track.example/1";
  private static final MediaType MERGE_PATCH =
      MediaType.parseMediaType("application/merge-patch+json");

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @Test
  void phone_isAddedCheckedAndRemoved() {
    Customer customer = customer(newTenant(), newEmail());

    patch(customer.browser(), Map.of("phone", PHONE))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.phone")
        .isEqualTo(PHONE);
    patch(customer.browser(), Map.of("name", "Ana Lima"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.phone")
        .isEqualTo(PHONE);
    patch(customer.browser(), Map.of("phone", "555-0100"))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.errors[0].field")
        .isEqualTo("phone");
    Map<String, Object> removal = new HashMap<>();
    removal.put("phone", null);
    patch(customer.browser(), removal)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.phone")
        .doesNotExist()
        .jsonPath("$.name")
        .isEqualTo("Ana Lima");
    assertThat(audited(customer.id()))
        .containsExactly("SIGN_IN_SUCCEEDED", "PHONE_CHANGED", "PHONE_CHANGED");
  }

  @Test
  void offers_areOffUntilTheCustomerAgrees_andKeptWhenLeftOut() {
    Customer customer = customer(newTenant(), newEmail());
    ApiSession browser = customer.browser();

    browser.get(PREFERENCES).expectBody().jsonPath("$.marketingEmails").isEqualTo(false);
    choose(browser, Map.of("orderUpdates", true, "marketingEmails", true));
    choose(browser, Map.of("orderUpdates", false))
        .expectBody()
        .jsonPath("$.orderUpdates")
        .isEqualTo(false)
        .jsonPath("$.marketingEmails")
        .isEqualTo(true);
    choose(browser, Map.of("orderUpdates", false, "marketingEmails", false));

    browser.get(PREFERENCES).expectBody().jsonPath("$.marketingEmails").isEqualTo(false);
    assertThat(audited(customer.id()))
        .containsExactly(
            "SIGN_IN_SUCCEEDED", "MARKETING_EMAILS_ACCEPTED", "MARKETING_EMAILS_STOPPED");
  }

  @Test
  void unconfirmedEmail_givesNoRecords_evenWithAnOlderToken() {
    Customer customer = customer(newTenant(), newEmail());
    jdbc()
        .sql("update users set email_verified_at = null where id = ?")
        .param(customer.id())
        .update();

    customer
        .browser()
        .get("/api/v1/me/export")
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("EMAIL_NOT_VERIFIED");
    delete(customer.browser(), PASSWORD)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("EMAIL_NOT_VERIFIED");
  }

  @Test
  void export_holdsEveryKindOfRecord_guestOnesIncluded() {
    Tenant tenant = newTenant();
    Customer customer = customer(tenant, newEmail());
    seedRecords(tenant, customer, "DELIVERED", Instant.now().minus(1, ChronoUnit.DAYS));

    JsonNode export = export(customer.browser());

    JsonNode sections = export.path("sections");
    assertThat(sections.path("account").get(0).path("email").asString())
        .isEqualTo(customer.email());
    assertThat(sections.path("addresses").get(0).path("line1").asString()).isEqualTo("9 Elm St");
    assertThat(sections.path("emailChanges").get(0).path("newEmail").asString())
        .isEqualTo("new-" + customer.email());
    assertThat(sections.path("orders")).hasSize(2);
    assertThat(sections.path("orders").findValuesAsString("orderNumber"))
        .containsExactlyInAnyOrder("AS-1", "AS-2");
    assertThat(sections.path("reservations").get(0).path("note").asString()).isEqualTo(WRITTEN);
    assertThat(sections.path("reservations").get(0).path("startsAt").asString()).endsWith("Z");
    assertThat(sections.path("contactMessages").get(0).path("message").asString())
        .isEqualTo(WRITTEN);
    assertThat(sections.path("cateringInquiries").get(0).path("message").asString())
        .isEqualTo(WRITTEN);
    assertThat(sections.path("loyaltyMembership").get(0).path("birthMonth").asInt()).isEqualTo(5);
    assertThat(sections.path("loyaltyPoints")).isEmpty();
    assertThat(sections.path("phoneNotes").get(0).path("note").asString()).isEqualTo(WRITTEN);
    assertThat(sections.path("emailPreferences").get(0).path("orderUpdates").asBoolean()).isTrue();
    assertThat(export.toString()).doesNotContain("argon2id");
    assertThat(audited(customer.id())).contains("ACCOUNT_DATA_EXPORTED");
  }

  @Test
  void deletion_erasesThePerson_keepsTheAccounts_andLeavesOtherRestaurantsAlone() {
    Tenant tenant = newTenant();
    String email = newEmail();
    Customer customer = customer(tenant, email);
    seedRecords(tenant, customer, "DELIVERED", Instant.now().minus(1, ChronoUnit.DAYS));
    Tenant otherTenant = newTenant();
    Customer elsewhere = customer(otherTenant, email);
    seedRecords(otherTenant, elsewhere, "DELIVERED", Instant.now().minus(1, ChronoUnit.DAYS));
    final String totals = orderTotals(tenant);

    delete(customer.browser(), WRONG_PASSWORD)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("CURRENT_PASSWORD_INCORRECT");
    delete(customer.browser(), PASSWORD).expectStatus().isNoContent();

    assertThat(customer.browser().refreshToken()).isNull();
    customer.browser().get(PROFILE).expectStatus().isUnauthorized();
    browser(tenant)
        .post("/api/v1/auth/login", Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isUnauthorized();
    assertThat(orderTotals(tenant)).isEqualTo(totals);
    assertThat(personalData(tenant))
        .doesNotContain(email, PHONE, WRITTEN, "Ana", "9 Elm St", "1 Main St", TRACKING)
        .contains(CustomerIdentity.ERASED_NAME, "deleted-" + customer.id());
    assertNoContactOnOrders(tenant);
    assertThat(personalData(otherTenant)).contains(email, WRITTEN, TRACKING);
    elsewhere.browser().get(PROFILE).expectStatus().isOk();
    assertThat(audited(customer.id())).contains("ACCOUNT_DELETED");

    // The address is free again, and the new account has nothing of the old one's.
    Customer again = customer(tenant, email);
    assertThat(export(again.browser()).path("sections").path("orders")).isEmpty();
  }

  @Test
  void deletion_waitsForOpenOrdersAndComingBookings_andErasesNothingMeanwhile() {
    Tenant tenant = newTenant();
    Customer customer = customer(tenant, newEmail());
    seedRecords(tenant, customer, "PREPARING", Instant.now().plus(1, ChronoUnit.DAYS));

    expectConflict(delete(customer.browser(), PASSWORD), "CUSTOMER_HAS_OPEN_ORDER");
    jdbc()
        .sql("update orders set status = 'DELIVERED' where tenant_id = ?")
        .param(tenant.getId())
        .update();
    expectConflict(delete(customer.browser(), PASSWORD), "CUSTOMER_HAS_COMING_RESERVATION");

    assertThat(personalData(tenant)).contains(customer.email(), WRITTEN);
    customer.browser().get(PROFILE).expectStatus().isOk();
    jdbc()
        .sql("update reservations set status = 'CANCELLED' where tenant_id = ?")
        .param(tenant.getId())
        .update();
    delete(customer.browser(), PASSWORD).expectStatus().isNoContent();
  }

  @Test
  void deletedAccount_cannotBeTurnedOnAgain() {
    Tenant tenant = newTenant();
    Customer customer = customer(tenant, newEmail());
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    delete(customer.browser(), PASSWORD).expectStatus().isNoContent();

    expectConflict(
        owner.send(
            HttpMethod.PUT,
            "/api/v1/admin/users/%s/status".formatted(customer.id()),
            Map.of("status", "ACTIVE"),
            headers -> {}),
        "ACCOUNT_DELETED");
  }

  private record Customer(UUID id, String email, ApiSession browser) {}

  private Customer customer(Tenant tenant, String email) {
    UUID id = saveUser(tenant, email, Role.CUSTOMER).getId();
    ApiSession browser = browser(tenant);
    browser.signIn(email, PASSWORD);
    return new Customer(id, email, browser);
  }

  /** One of everything the restaurant keeps about a customer, and an order placed as a guest. */
  private void seedRecords(Tenant tenant, Customer customer, String status, Instant bookedFor) {
    UUID location = stripeAccounts.saveLocation(tenant);
    for (String number : List.of("AS-1", "AS-2")) {
      stripeOrders.save(
          tenant, cola -> OrderFixtures.customerDelivery(location, customer.id(), cola, number));
    }
    jdbc()
        .sql(
            """
            update orders set status = :status, special_instructions = :written,
                label = :written
            where tenant_id = :tenantId
            """)
        .param("status", status)
        .param("written", WRITTEN)
        .param("tenantId", tenant.getId())
        .update();
    jdbc()
        .sql("update order_items set special_instructions = ? where tenant_id = ?")
        .params(WRITTEN, tenant.getId())
        .update();
    jdbc()
        .sql(
            """
            update orders set customer_id = null, guest_name = 'Ana', guest_email = :email,
                guest_phone = :phone
            where tenant_id = :tenantId and order_number = 'AS-2'
            """)
        .param("email", customer.email())
        .param("phone", PHONE)
        .param("tenantId", tenant.getId())
        .update();
    insert(
        """
        insert into deliveries (id, tenant_id, location_id, order_id, status, tracking_url)
        select id, tenant_id, location_id, id, 'DELIVERED', :tracking
        from orders where tenant_id = :tenantId
        """,
        tenant,
        customer,
        Map.of("tracking", TRACKING));
    OffsetDateTime starts = OffsetDateTime.ofInstant(bookedFor, ZoneOffset.UTC);
    insert(
        """
        insert into reservations (id, tenant_id, location_id, status, party_size, starts_at,
                                  ends_at, guest_name, guest_email, guest_phone, note)
        values (:id, :tenantId, :locationId, 'BOOKED', 2, :at, :until, 'Ana', :email, :phone,
                :written)
        """,
        tenant,
        customer,
        Map.of("locationId", location, "at", starts, "until", starts.plusHours(2)));
    insert(
        """
        insert into catering_inquiries (id, tenant_id, location_id, status, guest_name, guest_email,
                                        guest_phone, event_at, guests, handover, message,
                                        received_at)
        values (:id, :tenantId, :locationId, 'NEW', 'Ana', :email, :phone, :at, 20, 'PICKUP',
                :written, :at)
        """,
        tenant,
        customer,
        Map.of("locationId", location, "at", starts));
    insert(
        """
        insert into contact_messages (id, tenant_id, location_id, subject, message, guest_name,
                                      guest_email, guest_phone, received_at)
        values (:id, :tenantId, :locationId, 'FEEDBACK', :written, 'Ana', :email, :phone, :at)
        """,
        tenant,
        customer,
        Map.of("locationId", location, "at", starts));
    insert(
        """
        insert into phone_calls (id, tenant_id, location_id, phone, caller_name, started_at)
        values (:id, :tenantId, :locationId, :phone, 'Ana', :at)
        """,
        tenant,
        customer,
        Map.of("locationId", location, "at", starts));
    insert(
        """
        insert into phone_customers (id, tenant_id, location_id, phone, name, note)
        values (:id, :tenantId, :locationId, :phone, 'Ana', :written)
        """,
        tenant,
        customer,
        Map.of("locationId", location));
    insert(
        """
        insert into email_changes (id, tenant_id, user_id, old_email, new_email, expires_at)
        values (:id, :tenantId, :userId, :email, :newEmail, :at)
        """,
        tenant,
        customer,
        Map.of("userId", customer.id(), "newEmail", "new-" + customer.email(), "at", starts));
    customer
        .browser()
        .post(
            "/api/v1/me/addresses",
            Map.of(
                "line1", "9 Elm St",
                "city", "Springfield",
                "region", "IL",
                "postalCode", "62701",
                "countryCode", "US",
                "isDefault", false))
        .expectStatus()
        .isCreated();
    customer
        .browser()
        .send(
            HttpMethod.PUT,
            "/api/v1/loyalty/me/birthday",
            Map.of("month", 5, "day", 17),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private void insert(String sql, Tenant tenant, Customer customer, Map<String, ?> more) {
    Map<String, Object> values = new HashMap<>(more);
    values.put("id", UUID.randomUUID());
    values.put("tenantId", tenant.getId());
    values.put("email", customer.email());
    values.put("phone", PHONE);
    values.put("written", WRITTEN);
    values.keySet().removeIf(name -> !sql.contains(":" + name));
    jdbc().sql(sql).params(values).update();
  }

  /** Every row about people in the restaurant, as text. */
  private String personalData(Tenant tenant) {
    StringBuilder all = new StringBuilder();
    for (String table :
        Arrays.asList(
            "users",
            "customer_addresses",
            "email_changes",
            "orders",
            "order_items",
            "deliveries",
            "reservations",
            "catering_inquiries",
            "contact_messages",
            "phone_calls",
            "phone_customers",
            "loyalty_members")) {
      // The names above are this test's own; a table name can't be a parameter.
      jdbc()
          .sql("select cast(t as text) from %s t where tenant_id = ?".formatted(table))
          .param(tenant.getId())
          .query(String.class)
          .list()
          .forEach(all::append);
    }
    return all.toString();
  }

  private String orderTotals(Tenant tenant) {
    return jdbc()
        .sql("select sum(total) || '/' || sum(tax) from orders where tenant_id = ?")
        .param(tenant.getId())
        .query(String.class)
        .single();
  }

  /** Staff still see the orders, those placed as a guest included, but nobody to reach. */
  private void assertNoContactOnOrders(Tenant tenant) {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    JsonNode orders = read(owner, "/api/v1/orders").get("orders");
    assertThat(orders).hasSize(2);
    orders.forEach(row -> {
      assertThat(row.has("customerName")).isFalse();
      assertThat(read(owner, "/api/v1/orders/" + row.get("id").asString()).has("customer"))
          .isFalse();
    });
  }

  private static JsonNode read(ApiSession session, String path) {
    return JsonMapper.shared()
        .readTree(
            session.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody());
  }

  private List<String> audited(UUID userId) {
    return jdbc()
        .sql("select action from audit_events where target_id = ? order by created_at, id")
        .param(userId.toString())
        .query(String.class)
        .list();
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }

  private static JsonNode export(ApiSession browser) {
    return JsonMapper.shared()
        .readTree(
            browser
                .get(EXPORT)
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals(
                    HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"my-data.json\"")
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private static ResponseSpec delete(ApiSession browser, String password) {
    return browser.post(DELETION, Map.of("currentPassword", password));
  }

  private static ResponseSpec choose(ApiSession browser, Map<String, ?> choices) {
    return browser.send(HttpMethod.PUT, PREFERENCES, choices, headers -> {}).expectStatus().isOk();
  }

  private static ResponseSpec patch(ApiSession browser, Map<String, ?> changes) {
    String version = browser.get(PROFILE).returnResult().getResponseHeaders().getETag();
    return browser.send(
        HttpMethod.PATCH,
        PROFILE,
        changes,
        headers -> {
          headers.setContentType(MERGE_PATCH);
          headers.setIfMatch(version);
        });
  }

  private static void expectConflict(ResponseSpec response, String code) {
    response.expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo(code);
  }
}
