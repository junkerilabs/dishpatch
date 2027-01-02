package dev.manish.dishpatch.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class PublicSocketFactoryTest {

  private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

  private final PublicSocketFactory factory = new PublicSocketFactory();

  @Test
  void connect_toPrivateAddress_isRefusedWithAndWithoutTimeout() throws IOException {
    InetSocketAddress metadata = new InetSocketAddress("169.254.169.254", 80);
    try (Socket socket = factory.createSocket()) {
      assertThatThrownBy(() -> socket.connect(metadata))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("private network");
      assertThatThrownBy(() -> socket.connect(metadata, 100))
          .isInstanceOf(IOException.class)
          .hasMessageContaining("private network");
    }
  }

  @Test
  void connect_toNameNobodyLookedUp_isRefused() throws IOException {
    try (Socket socket = factory.createSocket()) {
      assertThatThrownBy(
              () -> socket.connect(InetSocketAddress.createUnresolved("mail.example.com", 25), 100))
          .isInstanceOf(UnknownHostException.class);
    }
  }

  @Test
  void testConnection_overTls_signsInThroughTheCheckedSocket() throws Exception {
    String password = TestData.password();
    GreenMail server = new GreenMail(ServerSetupTest.SMTPS.dynamicPort());
    server.start();
    try {
      server.setUser("orders", password);
      SmtpAccount account =
          new SmtpAccount(
              LOOPBACK.getHostAddress(),
              server.getSmtps().getPort(),
              TlsMode.IMPLICIT_TLS,
              "orders",
              password,
              TestData.email(),
              "Pasta Place");
      Properties properties =
          new SmtpSenders(Map.of("mail.smtp.writetimeout", "5000"), false)
              .javaMailProperties(account);
      // The test server is on this computer and signed its certificate itself.
      List<InetAddress> asked = new ArrayList<>();
      properties.put(
          "mail.smtp.socketFactory", new PublicSocketFactory(address -> !asked.add(address)));
      properties.setProperty("mail.smtp.ssl.trust", "*");
      properties.setProperty("mail.smtp.ssl.checkserveridentity", "false");
      JavaMailSenderImpl sender = new JavaMailSenderImpl();
      sender.setHost(account.host());
      sender.setPort(account.port());
      sender.setUsername(account.username());
      sender.setPassword(account.password());
      sender.setJavaMailProperties(properties);

      assertThatCode(sender::testConnection).doesNotThrowAnyException();
      assertThat(asked).containsExactly(LOOPBACK);
    } finally {
      server.stop();
    }
  }

  @Test
  void createSocket_alreadyConnected_isNotOffered() {
    assertThatThrownBy(() -> factory.createSocket("localhost", 25))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> factory.createSocket("localhost", 25, LOOPBACK, 0))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> factory.createSocket(LOOPBACK, 25))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> factory.createSocket(LOOPBACK, 25, LOOPBACK, 0))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
