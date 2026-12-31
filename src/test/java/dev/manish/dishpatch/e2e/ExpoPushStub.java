package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.List;
import org.awaitility.Awaitility;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for Expo's push service with an in-process WireMock server. There is no Expo project to
 * test with, so the answers follow its public API reference. Each test uses phones no other test
 * has, so tests share the server without a reset.
 */
final class ExpoPushStub {

  /** The server, which {@link ApiE2eTest} points the application at; see {@link DoorDashStub}. */
  static final WireMockServer SERVER = started();

  private static final String SEND = "/--/api/v2/push/send";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private ExpoPushStub() {}

  private static WireMockServer started() {
    WireMockServer server =
        new WireMockServer(WireMockConfiguration.options().dynamicPort().http2PlainDisabled(true));
    server.start();
    return server;
  }

  /** A phone whose messages arrive. */
  static String phone() {
    String token = token();
    answer(token, "{\"data\":[{\"status\":\"ok\",\"id\":\"%s\"}]}".formatted(TestData.hex(16)));
    return token;
  }

  /** A phone from which the app was removed. */
  static String phoneWithoutTheApp() {
    String token = token();
    answer(
        token,
        """
        {"data":[{"status":"error","message":"not a registered recipient",\
        "details":{"error":"DeviceNotRegistered"}}]}\
        """);
    return token;
  }

  /** A phone whose messages the service cannot take now. */
  static String phoneDuringAnOutage() {
    String token = token();
    SERVER.stubFor(
        post(urlPathEqualTo(SEND))
            .withRequestBody(containing(token))
            .willReturn(aResponse().withStatus(503)));
    return token;
  }

  private static String token() {
    return "ExponentPushToken[%s]".formatted(TestData.hex(22));
  }

  private static void answer(String token, String body) {
    SERVER.stubFor(
        post(urlPathEqualTo(SEND))
            .withRequestBody(containing(token))
            .willReturn(aResponse().withHeader("Content-Type", "application/json").withBody(body)));
  }

  /** Every message the application sent to a phone, once there are that many. */
  static List<JsonNode> await(String token, int messages) {
    Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> sentTo(token).size() >= messages);
    return sentTo(token);
  }

  /** Every message the application sent to a phone. */
  static List<JsonNode> sentTo(String token) {
    return SERVER
        .findAll(postRequestedFor(urlPathEqualTo(SEND)).withRequestBody(containing(token)))
        .stream()
        .flatMap(request -> JSON.readTree(request.getBodyAsString()).valueStream())
        .filter(message -> token.equals(message.get("to").asString()))
        .toList();
  }
}
