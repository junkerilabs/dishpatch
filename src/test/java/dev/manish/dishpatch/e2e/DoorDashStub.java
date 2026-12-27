package dev.manish.dishpatch.e2e;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;

/**
 * Stands in for DoorDash's Drive API with an in-process WireMock server. There is no DoorDash
 * account to test with, so the stubs follow its public API reference. Tests stub the calls they
 * expect and reset the stub afterwards.
 */
final class DoorDashStub {

  /**
   * The server, which {@link ApiE2eTest} points the application at. The JDK client's upgrade to
   * plain-text HTTP/2 breaks its POSTs to WireMock, so it is off; DoorDash itself is on TLS.
   */
  static final WireMockServer SERVER = started();

  /** The access key's secret a test location saves. */
  static final String SIGNING_SECRET = TestData.secret("", 43);

  /** What DoorDash sends in the {@code Authorization} header of a test location's webhooks. */
  static final String WEBHOOK_AUTHORIZATION = TestData.secret("Basic ", 40);

  /** The settings a test location saves. */
  static final Map<String, String> SETTINGS =
      Map.of("developerId", UUID.randomUUID().toString(), "keyId", UUID.randomUUID().toString());

  /** The secrets a test location saves. */
  static final Map<String, String> SECRETS =
      Map.of("signingSecret", SIGNING_SECRET, "webhookAuthorization", WEBHOOK_AUTHORIZATION);

  private DoorDashStub() {}

  private static WireMockServer started() {
    WireMockServer server =
        new WireMockServer(WireMockConfiguration.options().dynamicPort().http2PlainDisabled(true));
    server.start();
    return server;
  }
}
