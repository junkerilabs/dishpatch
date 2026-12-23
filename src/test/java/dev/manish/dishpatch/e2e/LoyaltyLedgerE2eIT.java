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
 * Over real HTTP (KAN-128, KAN-262): a manager gives a member points and reads the ledger, the
 * member page and the redemptions with the member's email masked everywhere, but only the owner
 * sees full addresses and downloads the ledger, member and redemption exports as CSV files.
 */
class LoyaltyLedgerE2eIT extends ApiE2eTest {

  private static final String LOYALTY = "/api/v1/loyalty";

  @Test
  void managerReadsTheLedger_andOnlyTheOwnerDownloadsTheExports() {
    Tenant tenant = newTenant();
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    String customerEmail = newEmail();
    final UUID customerId = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession customer = browser(tenant);
    customer.signIn(customerEmail, PASSWORD);
    customer.post(LOYALTY + "/me/join", null).expectStatus().isOk();

    manager
        .post(
            "%s/members/%s/adjustments".formatted(LOYALTY, customerId),
            Map.of("points", 120, "reason", "Birthday treat"))
        .expectStatus()
        .isOk();

    String maskedEmail =
        "%c***%s"
            .formatted(
                customerEmail.charAt(0), customerEmail.substring(customerEmail.indexOf('@')));
    manager
        .get("%s/transactions?userId=%s".formatted(LOYALTY, customerId))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.transactions[0].reason")
        .isEqualTo("Birthday treat")
        .jsonPath("$.transactions[0].member.email")
        .isEqualTo(maskedEmail);
    manager
        .get("%s/members/%s".formatted(LOYALTY, customerId))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.email")
        .isEqualTo(maskedEmail);
    manager
        .get("%s/members/%s/transactions".formatted(LOYALTY, customerId))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.transactions[0].member.email")
        .isEqualTo(maskedEmail);
    owner
        .get("%s/transactions?userId=%s".formatted(LOYALTY, customerId))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.transactions[0].member.email")
        .isEqualTo(customerEmail);
    manager
        .get(LOYALTY + "/redemptions")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.redemptions")
        .isEmpty();

    manager
        .get(LOYALTY + "/members")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.members[0].email")
        .isEqualTo(maskedEmail);
    manager.get(LOYALTY + "/members/export").expectStatus().isForbidden();
    manager.get(LOYALTY + "/transactions/export").expectStatus().isForbidden();
    manager.get(LOYALTY + "/redemptions/export").expectStatus().isForbidden();

    assertThat(download(owner, "/transactions/export", "transactions"))
        .contains("Birthday treat")
        .contains(customerEmail);
    assertThat(download(owner, "/members/export", "members"))
        .contains(customerId.toString())
        .contains(",120,0,120,");
    assertThat(download(owner, "/redemptions/export", "redemptions").lines())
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
