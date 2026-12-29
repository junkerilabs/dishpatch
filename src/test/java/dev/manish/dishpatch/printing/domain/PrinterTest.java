package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

class PrinterTest {

  /** A quick bcrypt, as the application hashes claim codes, at the lowest cost. */
  private static final PasswordEncoder CODES = new BCryptPasswordEncoder(4);

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");
  private static final Duration OFFLINE_AFTER = Duration.ofSeconds(90);

  private static Printer printer() {
    return new Printer(UUID.randomUUID(), "60A44C3B0F12", "Kitchen", PrinterRole.KITCHEN);
  }

  /** Sets the columns that only the printers' messages write. */
  private static Printer seen(Instant lastSeenAt, String lastState, boolean signedOff) {
    Printer printer = printer();
    ReflectionTestUtils.setField(printer, "lastSeenAt", lastSeenAt);
    ReflectionTestUtils.setField(printer, "lastState", lastState);
    ReflectionTestUtils.setField(printer, "signedOff", signedOff);
    return printer;
  }

  @Test
  void constructor_keepsTheDetails_andDerivesTheCommandTopic() {
    UUID location = UUID.randomUUID();
    Printer printer = new Printer(location, "60A44C3B0F12", "Front", PrinterRole.RECEIPT);

    assertThat(printer.getLocationId()).isEqualTo(location);
    assertThat(printer.getCpuId()).isEqualTo("60A44C3B0F12");
    assertThat(printer.getName()).isEqualTo("Front");
    assertThat(printer.getRole()).isEqualTo(PrinterRole.RECEIPT);
    assertThat(printer.commandTopic()).isEqualTo("Prn60A44C3B0F12");
    assertThat(printer.getLastSeenAt()).isEmpty();
    assertThat(printer.state()).isEqualTo(PrinterState.UNKNOWN);
  }

  @Test
  void constructor_stripsTheName() {
    assertThat(new Printer(UUID.randomUUID(), "A1", "  Bar  ", PrinterRole.RECEIPT).getName())
        .isEqualTo("Bar");
  }

  @Test
  void constructor_noLocation_isProgrammingError() {
    assertThatNullPointerException()
        .isThrownBy(() -> new Printer(null, "A1", "Kitchen", PrinterRole.KITCHEN));
  }

  static Stream<Arguments> invalidDetails() {
    String longName = "n".repeat(Printer.MAX_NAME_LENGTH + 1);
    return Stream.of(
        Arguments.of(null, "Kitchen", PrinterRole.KITCHEN, "cpuId"),
        Arguments.of("", "Kitchen", PrinterRole.KITCHEN, "cpuId"),
        Arguments.of("Prn/#", "Kitchen", PrinterRole.KITCHEN, "cpuId"),
        // A reported "Prn1234" is read as CPU id 1234, so no CPU id may start with the prefix.
        Arguments.of("Prn1234", "Kitchen", PrinterRole.KITCHEN, "cpuId"),
        Arguments.of("A".repeat(65), "Kitchen", PrinterRole.KITCHEN, "cpuId"),
        Arguments.of("A1", null, PrinterRole.KITCHEN, "name"),
        Arguments.of("A1", "   ", PrinterRole.KITCHEN, "name"),
        Arguments.of("A1", longName, PrinterRole.KITCHEN, "name"),
        Arguments.of("A1", "Kitchen", null, "role"));
  }

  @ParameterizedTest
  @MethodSource("invalidDetails")
  void constructor_invalidDetail_isValidationFailure(
      String cpuId, String name, PrinterRole role, String field) {
    assertThatThrownBy(() -> new Printer(UUID.randomUUID(), cpuId, name, role))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED))
        .satisfies(e -> assertThat(((DomainException) e).getBody().getDetail()).startsWith(field));
  }

  @ParameterizedTest
  @CsvSource({"60A44C3B0F12, 60A44C3B0F12", "Prn60A44C3B0F12, 60A44C3B0F12"})
  void cpuIdOf_acceptsTheCpuIdOrTheCommandTopic(String reported, String cpuId) {
    assertThat(Printer.cpuIdOf(reported)).isEqualTo(cpuId);
  }

  @Test
  void isOnline_neverSeen_isOffline() {
    assertThat(printer().isOnline(NOW, OFFLINE_AFTER)).isFalse();
  }

  @Test
  void isOnline_seenWithinTheThreshold_isOnline() {
    assertThat(seen(NOW.minus(OFFLINE_AFTER), "9800", false).isOnline(NOW, OFFLINE_AFTER)).isTrue();
  }

  @Test
  void isOnline_silentLongerThanTheThreshold_isOffline() {
    assertThat(
            seen(NOW.minus(OFFLINE_AFTER).minusMillis(1), "9800", false)
                .isOnline(NOW, OFFLINE_AFTER))
        .isFalse();
  }

  @Test
  void isOnline_signedOffSinceItsLastMessage_isOffline() {
    assertThat(seen(NOW, "9800", true).isOnline(NOW, OFFLINE_AFTER)).isFalse();
  }

  @Test
  void state_decodesTheLastStatus() {
    Printer printer = seen(NOW, "0801", false);

    assertThat(printer.getLastSeenAt()).contains(NOW);
    assertThat(printer.state().problems()).containsExactly(PrinterState.Problem.OUT_OF_PAPER);
    assertThat(printer.state().connection()).isEqualTo(PrinterState.Connection.ETHERNET);
  }

  @Test
  void claim_withTheCurrentCode_claimsThePrinter_andForgetsTheCode() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaim(CODES.encode("48201937"), now.plusSeconds(900));

    assertThat(printer.isClaimed()).isFalse();
    assertThat(printer.claim(code -> CODES.matches("48201937", code), now.plusSeconds(900)))
        .isTrue();
    assertThat(printer.isClaimed()).isTrue();
    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isFalse();
  }

  @Test
  void claim_afterTheCodeExpires_fails_andTheCodeStopsWorking() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaim(CODES.encode("48201937"), now);

    assertThat(printer.claim(code -> CODES.matches("48201937", code), now.plusSeconds(1)))
        .isFalse();
    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isFalse();
    assertThat(printer.isClaimed()).isFalse();
  }

  @Test
  void claim_fiveWrongCodes_useTheCodeUp_untilNewOneIsPrinted() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaim(CODES.encode("48201937"), now.plusSeconds(900));
    for (int attempt = 0; attempt < Printer.MAX_CLAIM_ATTEMPTS; attempt++) {
      assertThat(printer.claim(code -> CODES.matches("00000000", code), now)).isFalse();
    }

    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isFalse();

    printer.startClaim(CODES.encode("11112222"), now.plusSeconds(900));
    assertThat(printer.claim(code -> CODES.matches("11112222", code), now)).isTrue();
  }

  @Test
  void claim_fourWrongCodesThenTheRightOne_claims() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaim(CODES.encode("48201937"), now.plusSeconds(900));
    for (int attempt = 1; attempt < Printer.MAX_CLAIM_ATTEMPTS; attempt++) {
      assertThat(printer.claim(code -> CODES.matches("00000000", code), now)).isFalse();
    }

    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isTrue();
  }

  @Test
  void claim_withNoCodePrintedOrNoCodeTyped_fails() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");

    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isFalse();
    printer.startClaim(CODES.encode("48201937"), now.plusSeconds(900));
    assertThat(printer.claim(hash -> false, now)).isFalse();
  }

  @Test
  void claim_withCodePrintedThroughTheLocationsOwnBroker_belongsToThatBroker() {
    Printer printer = printer();
    UUID broker = UUID.randomUUID();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaimOnOwnBroker(broker, CODES.encode("48201937"), now.plusSeconds(900));

    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isTrue();
    assertThat(printer.getClaimBrokerId()).contains(broker);
  }

  @Test
  void startClaim_afterCodeFromTheLocationsOwnBroker_belongsToThePlatforms() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaimOnOwnBroker(
        UUID.randomUUID(), CODES.encode("48201937"), now.plusSeconds(900));

    printer.startClaim(CODES.encode("11112222"), now.plusSeconds(900));

    assertThat(printer.getClaimBrokerId()).isEmpty();
    assertThat(printer.claim(code -> CODES.matches("48201937", code), now)).isFalse();
  }

  @Test
  void startClaim_onClaimedPrinter_isRefused() {
    Printer printer = printer();
    Instant now = Instant.parse("2026-12-22T12:00:00Z");
    printer.startClaim(CODES.encode("48201937"), now.plusSeconds(900));
    printer.claim(code -> CODES.matches("48201937", code), now);

    assertThatThrownBy(() -> printer.startClaim(CODES.encode("11112222"), now.plusSeconds(900)))
        .isInstanceOf(IllegalStateException.class);
  }
}
