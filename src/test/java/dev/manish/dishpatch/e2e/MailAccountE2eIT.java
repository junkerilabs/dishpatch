package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

/** The shipped settings let a restaurant's mail account reach public servers over TLS only. */
class MailAccountE2eIT extends ApiE2eTest {

  private static final String ACCOUNT = "/api/v1/admin/mail-account";

  private ApiSession owner;

  @BeforeEach
  void setUp() {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
  }

  @Test
  void aServerOnThePlatformsNetwork_isRefusedAndNeverConnectedTo() throws IOException {
    try (ServerSocket internal = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      expectRefused("127.0.0.1", internal.getLocalPort(), "STARTTLS");

      internal.setSoTimeout(200);
      assertThatThrownBy(internal::accept).isInstanceOf(SocketTimeoutException.class);
    }
    expectRefused("169.254.169.254", 80, "IMPLICIT_TLS");
  }

  @Test
  void aServerWithoutTls_isRefused() {
    expectRefused("203.0.113.10", 25, "NONE");
  }

  private void expectRefused(String host, int port, String tlsMode) {
    Map<String, Object> request =
        Map.of(
            "host",
            host,
            "port",
            port,
            "tlsMode",
            tlsMode,
            "username",
            "orders",
            "password",
            TestData.password(),
            "fromAddress",
            TestData.email(),
            "fromName",
            "Pasta Place");
    owner
        .send(
            HttpMethod.PUT, ACCOUNT, request, headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("MAIL_SERVER_NOT_ALLOWED");
    owner.get(ACCOUNT).expectBody().jsonPath("$.ownAccount").isEqualTo(false);
  }
}
