package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A guest writes to a location over real HTTP, both sides get an email, and staff read the message
 * (KAN-314). The rate limit is lowered so it can be reached.
 */
@TestPropertySource(
    properties = {
      "dishpatch.rate-limit.policies[0].name=contact-message",
      "dishpatch.rate-limit.policies[0].method=POST",
      "dishpatch.rate-limit.policies[0].path=/api/v1/locations/*/contact-messages",
      "dishpatch.rate-limit.policies[0].capacity=6",
      "dishpatch.rate-limit.policies[0].period=1h"
    })
class ContactMessageE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;

  /** One test, because the rate limit counts every request from this address. */
  @Test
  void message_goesFromTheGuest_toTheStaff_andNoFurther() throws Exception {
    Tenant tenant = newTenant();
    final UUID location = TestLocations.insert(jdbc(), tenant.getId());
    // The location has no contact email, so its copy goes to the owner.
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession guest = browser(tenant);
    final String email = newEmail();

    // 1 and 2: a second line in the name could start a new email header, and the subject is fixed.
    refused(guest, location, "name", "Ana\r\nBcc: everyone@example.com", email);
    refused(guest, location, "subject", "CATERING", email);

    // 3 and 4: accepted, with a phone and without.
    final String first = sent(guest, location, message(email));
    Map<String, Object> second = message(email);
    second.put("phone", "+12175550123");
    second.put("subject", "FEEDBACK");
    final String newest = sent(guest, location, second);

    assertThat(Mailbox.text(mailbox().await("Downtown received your message", email)))
        .contains("+12175550100")
        .doesNotContain("Ana")
        .doesNotContain("parking");
    MimeMessage notice = mailbox().await("New message at Downtown: Question", ownerEmail);
    assertThat(((InternetAddress) notice.getReplyTo()[0]).getAddress())
        .isEqualTo(email.toLowerCase(Locale.ROOT));
    assertThat(Mailbox.text(notice)).contains("Is there <b>parking</b>?").doesNotContain("Phone:");
    // What the guest typed is shown as text, never as markup.
    assertThat(Mailbox.html(notice)).contains("Is there &lt;b&gt;parking&lt;/b&gt;?");
    assertThat(Mailbox.text(mailbox().await("New message at Downtown: Feedback", ownerEmail)))
        .contains("Phone: +12175550123");

    JsonNode listed =
        body(signedIn(tenant, location)
                .get(path(location))
                .expectStatus()
                .isOk()
                .expectHeader()
                .cacheControl(CacheControl.noStore()))
            .get("content");
    assertThat(listed.size()).isEqualTo(2);
    assertThat(listed.get(0).get("id").asString()).isEqualTo(newest);
    assertThat(listed.get(0).get("phone").asString()).isEqualTo("+12175550123");
    assertThat(listed.get(1).get("id").asString()).isEqualTo(first);
    assertThat(listed.get(1).get("subject").asString()).isEqualTo("QUESTION");
    assertThat(listed.get(1).get("message").asString()).isEqualTo("Is there <b>parking</b>?");
    othersSeeNothing(tenant, location);

    // 5: another restaurant's guests cannot reach this location. 6 uses the limit up.
    browser(newTenant()).post(path(location), message(email)).expectStatus().isNotFound();
    refused(guest, location, "message", " \u2003", email);
    guest
        .post(path(location), message(email))
        .expectStatus()
        .isEqualTo(429)
        .expectHeader()
        .exists(HttpHeaders.RETRY_AFTER);
  }

  private void othersSeeNothing(Tenant tenant, UUID location) {
    UUID next = TestLocations.insert(jdbc(), tenant.getId());
    signedIn(tenant, next).get(path(location)).expectStatus().isForbidden();
    Tenant other = newTenant();
    String stranger = newEmail();
    saveUser(other, stranger, Role.OWNER);
    ApiSession owner = browser(other);
    owner.signIn(stranger, PASSWORD);
    owner.get(path(location)).expectStatus().isNotFound();
    browser(tenant).get(path(location)).expectStatus().isUnauthorized();
  }

  private ApiSession signedIn(Tenant tenant, UUID location) {
    String email = newEmail();
    TestStaff.assign(jdbc(), tenant.getId(), saveUser(tenant, email, Role.STAFF).getId(), location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static void refused(
      ApiSession guest, UUID location, String field, String value, String email) {
    Map<String, Object> message = message(email);
    message.put(field, value);
    guest.post(path(location), message).expectStatus().isBadRequest();
  }

  private static String sent(ApiSession guest, UUID location, Object message) {
    return body(guest.post(path(location), message).expectStatus().isCreated())
        .get("id")
        .asString();
  }

  private static Map<String, Object> message(String email) {
    return new HashMap<>(
        Map.of(
            "name", "Ana",
            "email", email,
            "subject", "QUESTION",
            "message", " Is there <b>parking</b>? "));
  }

  private static String path(UUID location) {
    return "/api/v1/locations/%s/contact-messages".formatted(location);
  }

  private static JsonNode body(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }
}
