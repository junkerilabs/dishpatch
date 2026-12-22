package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/**
 * Over real HTTP (KAN-128): a manager gives a member points, then reads the ledger and the
 * redemptions and downloads the ledger, member and redemption exports as CSV files.
 */
class LoyaltyLedgerE2eIT extends ApiE2eTest {

  private static final String LOYALTY = "/api/v1/loyalty";

  @Test
  void managerReadsTheLedger_andDownloadsTheExports() {
    Tenant tenant = newTenant();
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    String customerEmail = newEmail();
    final UUID customerId = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    ApiSession customer = browser(tenant);
    customer.signIn(customerEmail, PASSWORD);
    customer.post(LOYALTY + "/me/join", null).expectStatus().isOk();

    manager
        .post(
            "%s/members/%s/adjustments".formatted(LOYALTY, customerId),
            Map.of("points", 120, "reason", "Birthday treat"))
        .expectStatus()
        .isOk();

    manager
        .get("%s/transactions?userId=%s".formatted(LOYALTY, customerId))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.transactions[0].reason")
        .isEqualTo("Birthday treat")
        .jsonPath("$.transactions[0].member.email")
        .isEqualTo(customerEmail);
    manager
        .get(LOYALTY + "/redemptions")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.redemptions")
        .isEmpty();

    assertThat(download(manager, "/transactions/export", "transactions"))
        .contains("Birthday treat")
        .contains(customerEmail);
    assertThat(download(manager, "/members/export", "members"))
        .contains(customerId.toString())
        .contains(",120,0,120,");
    assertThat(download(manager, "/redemptions/export", "redemptions").lines())
        .containsExactly("Date,Member,Email,Redeemed,Points spent,Order,Reversed at");
  }

  private static String download(ApiSession session, String path, String name) {
    var result =
        session
            .get(LOYALTY + path)
            .expectStatus()
            .isOk()
            .expectHeader()
            .contentTypeCompatibleWith("text/csv")
            .expectBody()
            .returnResult();
    assertThat(result.getResponseHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
        .startsWith("attachment; filename=\"loyalty-%s-".formatted(name));
    byte[] body = result.getResponseBody();
    assertThat(body).isNotNull();
    return new String(body, StandardCharsets.UTF_8);
  }
}
