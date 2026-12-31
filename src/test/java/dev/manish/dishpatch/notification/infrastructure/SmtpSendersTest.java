package dev.manish.dishpatch.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class SmtpSendersTest {

  private static final Map<String, String> SYSTEM_PROPERTIES =
      Map.of(
          "mail.smtp.connectiontimeout", "5000",
          "mail.smtp.timeout", "10000",
          "mail.smtp.writetimeout", "10000",
          "mail.smtp.starttls.enable", "false");
  private static final String PASSWORD = TestData.password();
  private static final String FROM = TestData.email();

  private final SmtpSenders safe = new SmtpSenders(SYSTEM_PROPERTIES, false);

  @Test
  void forAccount_starttls_requiresTheUpgradeAndChecksTheCertificateName() {
    JavaMailSenderImpl sender = safe.forAccount(account("203.0.113.10", TlsMode.STARTTLS));

    assertThat(sender.getJavaMailProperties())
        .containsEntry("mail.smtp.starttls.enable", "true")
        .containsEntry("mail.smtp.starttls.required", "true")
        .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
        .containsEntry("mail.smtp.auth", "true")
        .containsEntry("mail.smtp.connectiontimeout", "5000")
        .containsEntry("mail.smtp.timeout", "10000")
        .containsEntry("mail.smtp.writetimeout", "10000")
        .doesNotContainKey("mail.smtp.ssl.enable");
    assertThat(sender.getHost()).isEqualTo("203.0.113.10");
    assertThat(sender.getPort()).isEqualTo(587);
    assertThat(sender.getUsername()).isEqualTo("shop-user");
    assertThat(sender.getPassword()).isEqualTo(PASSWORD);
  }

  @Test
  void forAccount_implicitTls_usesTlsFromTheFirstByte() {
    JavaMailSenderImpl sender = safe.forAccount(account("203.0.113.10", TlsMode.IMPLICIT_TLS));

    assertThat(sender.getJavaMailProperties())
        .containsEntry("mail.smtp.ssl.enable", "true")
        .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
        .doesNotContainKey("mail.smtp.starttls.enable");
  }

  @Test
  void forAccount_withoutTls_isRefused() {
    SmtpAccount account = account("203.0.113.10", TlsMode.NONE);

    assertThatThrownBy(() -> safe.forAccount(account))
        .isInstanceOf(MailSendException.class)
        .hasMessageContaining("no TLS");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "localhost",
        "127.0.0.1",
        "10.1.2.3",
        "172.16.0.1",
        "192.168.1.1",
        "169.254.169.254",
        "0.0.0.0",
        "224.0.0.251",
        "192.0.0.8",
        "198.18.0.1",
        "255.255.255.255",
        // The same private addresses written as IPv6: mapped, compatible, NAT64 and 6to4.
        "::1",
        "::",
        "::ffff:10.1.2.3",
        "::ffff:127.0.0.1",
        "0:0:0:0:0:ffff:a9fe:a9fe",
        "::10.1.2.3",
        "64:ff9b::10.1.2.3",
        "2002:a01:203::1",
        "fd12:3456:789a::1",
        "fe80::1",
        "ff02::1"
      })
  void forAccount_onPrivateNetwork_isRefused(String host) {
    SmtpAccount account = account(host, TlsMode.STARTTLS);

    assertThatThrownBy(() -> safe.forAccount(account))
        .isInstanceOf(MailSendException.class)
        .hasMessageContaining("private network");
  }

  @Test
  void forAccount_hostThatDoesNotResolve_isRefused() {
    // The .invalid top-level domain never resolves (RFC 2606).
    SmtpAccount account = account("smtp.dishpatch.invalid", TlsMode.STARTTLS);

    assertThatThrownBy(() -> safe.forAccount(account))
        .isInstanceOf(MailSendException.class)
        .hasMessageContaining("could not be resolved");
  }

  @Test
  void forAccount_unsafeAllowed_acceptsLocalServerWithoutTls() {
    SmtpSenders unsafe = new SmtpSenders(SYSTEM_PROPERTIES, true);

    JavaMailSenderImpl sender = unsafe.forAccount(account("localhost", TlsMode.NONE));

    assertThat(sender.getJavaMailProperties())
        .doesNotContainKeys("mail.smtp.starttls.enable", "mail.smtp.ssl.enable");
  }

  @Test
  void forAccount_withoutSignIn_setsNoCredentials() {
    SmtpAccount account =
        new SmtpAccount("203.0.113.10", 25, TlsMode.STARTTLS, "", "", FROM, "Pasta Place");

    JavaMailSenderImpl sender = safe.forAccount(account);

    assertThat(sender.getUsername()).isNull();
    assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.auth", "false");
  }

  @Test
  void forAccount_systemAccountWithoutTimeouts_addsNone() {
    SmtpSenders noTimeouts = new SmtpSenders(Map.of(), false);

    JavaMailSenderImpl sender = noTimeouts.forAccount(account("203.0.113.10", TlsMode.STARTTLS));

    assertThat(sender.getJavaMailProperties())
        .doesNotContainKeys(
            "mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout");
  }

  @Test
  void connecting_toPrivateAddressAfterTheFirstCheck_isRefusedOnTheSocket() throws Exception {
    // What a host does that answers with a public address first and a private one afterwards.
    try (ServerSocket internal = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      JavaMailSenderImpl sender = safe.forAccount(account("203.0.113.10", TlsMode.IMPLICIT_TLS));
      sender.setHost(internal.getInetAddress().getHostAddress());
      sender.setPort(internal.getLocalPort());

      assertThatThrownBy(sender::testConnection)
          .isInstanceOf(MessagingException.class)
          .hasStackTraceContaining("private network");

      internal.setSoTimeout(200);
      assertThatThrownBy(internal::accept).isInstanceOf(SocketTimeoutException.class);
    }
  }

  @Test
  void requireWorking_serverThatMayNotBeUsed_isRefused() {
    assertThat(codeOf(account("10.1.2.3", TlsMode.STARTTLS)))
        .isEqualTo(NotificationErrorCode.MAIL_SERVER_NOT_ALLOWED);
    assertThat(codeOf(account("203.0.113.10", TlsMode.NONE)))
        .isEqualTo(NotificationErrorCode.MAIL_SERVER_NOT_ALLOWED);
    assertThat(codeOf(account("smtp.dishpatch.invalid", TlsMode.STARTTLS)))
        .isEqualTo(NotificationErrorCode.MAIL_SERVER_UNREACHABLE);
  }

  private ErrorCode codeOf(SmtpAccount account) {
    return catchThrowableOfType(DomainException.class, () -> safe.requireWorking(account)).code();
  }

  @Test
  void refused_namesWhatFailedAndNeverRepeatsTheServer() {
    MessagingException banner = new MessagingException("554 internal banner");

    assertThat(refusal(new AuthenticationFailedException(banner.getMessage())))
        .isEqualTo(NotificationErrorCode.MAIL_SIGN_IN_REFUSED);
    assertThat(refusal(new MailAuthenticationException(banner)))
        .isEqualTo(NotificationErrorCode.MAIL_SIGN_IN_REFUSED);
    assertThat(refusal(banner)).isEqualTo(NotificationErrorCode.MAIL_SERVER_UNREACHABLE);
    assertThat(refusal(new MailSendException("No connection", banner, Map.of("mail", banner))))
        .isEqualTo(NotificationErrorCode.MAIL_SERVER_UNREACHABLE);
    assertThat(refusal(new MailSendException(Map.of("mail", banner))))
        .isEqualTo(NotificationErrorCode.MAIL_NOT_ACCEPTED);
  }

  private static ErrorCode refusal(Exception failure) {
    DomainException refused = SmtpSenders.refused(failure);
    assertThat(refused.getBody().getDetail()).doesNotContain("554", "banner");
    return refused.code();
  }

  @Test
  void smtpAccount_toString_leavesThePasswordOut() {
    assertThat(account("203.0.113.10", TlsMode.STARTTLS).toString()).doesNotContain(PASSWORD);
  }

  private static SmtpAccount account(String host, TlsMode tlsMode) {
    return new SmtpAccount(host, 587, tlsMode, "shop-user", PASSWORD, FROM, "Pasta Place");
  }
}
