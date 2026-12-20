package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;

/**
 * Runs the real server, because the proxy trust lives in Tomcat's connector rather than in the
 * Spring filters that MockMvc exercises. Requests come from 127.0.0.1.
 */
class HttpEdgeIT {

  private static final String CLIENT = TestData.publicIpv4();

  @Nested
  @SpringBootTest(
      webEnvironment = WebEnvironment.RANDOM_PORT,
      properties = "TRUSTED_PROXIES=127.0.0.1/32")
  @Import({PostgresContainerConfiguration.class, Probe.class})
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class FromTrustedProxy {

    @LocalServerPort private int port;

    @Test
    void forwardedFor_fromTrustedProxy_becomesTheClientAddress() throws Exception {
      HttpResponse<String> response =
          send(port, "/edge-probe", "X-Forwarded-For", CLIENT + ", 127.0.0.1");

      assertThat(response.body()).isEqualTo(CLIENT + " http false");
    }

    @Test
    void forwardedProto_fromTrustedProxy_marksTheRequestSecureAndAddsHsts() throws Exception {
      HttpResponse<String> probe = send(port, "/edge-probe", "X-Forwarded-Proto", "https");
      HttpResponse<String> api = send(port, "/api/v1/anything", "X-Forwarded-Proto", "https");

      assertThat(probe.body()).endsWith("https true");
      assertThat(api.headers().firstValue("Strict-Transport-Security"))
          .contains("max-age=31536000 ; includeSubDomains");
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = WebEnvironment.RANDOM_PORT,
      properties = "TRUSTED_PROXIES=192.0.2.10/32")
  @Import({PostgresContainerConfiguration.class, Probe.class})
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class FromUntrustedAddress {

    @LocalServerPort private int port;

    @Test
    void forwardedHeaders_fromUntrustedAddress_areIgnored() throws Exception {
      HttpResponse<String> probe =
          send(port, "/edge-probe", "X-Forwarded-For", CLIENT, "X-Forwarded-Proto", "https");
      HttpResponse<String> api = send(port, "/api/v1/anything", "X-Forwarded-Proto", "https");

      assertThat(probe.body()).isEqualTo("127.0.0.1 http false");
      assertThat(api.headers().firstValue("Strict-Transport-Security")).isEmpty();
    }

    @Test
    void responses_nameNoServerOrFramework() throws Exception {
      HttpResponse<String> response = send(port, "/anything");

      assertThat(response.statusCode()).isEqualTo(401);
      assertThat(response.headers().map())
          .doesNotContainKeys("server", "x-powered-by", "x-application-context");
    }

    @Test
    void malformedRequest_errorPageNamesNoServerVersion() throws IOException {
      String response = sendRaw(port, "GET /%zz HTTP/1.1\r\nHost: localhost\r\n\r\n");

      assertThat(response).startsWith("HTTP/1.1 400");
      assertThat(response).doesNotContainIgnoringCase("tomcat").doesNotContain("Server:");
    }
  }

  private static HttpResponse<String> send(int port, String path, String... headers)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
    if (headers.length > 0) {
      request.headers(headers);
    }
    try (HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
  }

  private static String sendRaw(int port, String request) throws IOException {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
      socket.setSoTimeout(5_000);
      OutputStream out = socket.getOutputStream();
      out.write(request.getBytes(StandardCharsets.US_ASCII));
      out.flush();
      InputStream in = socket.getInputStream();
      return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    }
  }

  /** Answers /edge-probe with the client address, scheme and secure flag the server settled on. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Probe {

    @Bean
    FilterRegistrationBean<Filter> edgeProbe() {
      FilterRegistrationBean<Filter> registration =
          new FilterRegistrationBean<>((request, response, chain) -> {
            HttpServletRequest http = (HttpServletRequest) request;
            response.setContentType("text/plain");
            response
                .getWriter()
                .write(http.getRemoteAddr() + " " + http.getScheme() + " " + http.isSecure());
          });
      registration.addUrlPatterns("/edge-probe");
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return registration;
    }
  }
}
