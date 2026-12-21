package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PrintOptionsTest {

  private static final String LONG = "x".repeat(PrintOptions.MAX_RECEIPT_TEXT_LENGTH + 1);

  @Test
  void defaults_printOneCustomerReceiptWhenPlaced_inAscii() {
    assertThat(PrintOptions.DEFAULT.autoPrint()).isEqualTo(AutoPrint.ON_PLACED);
    assertThat(PrintOptions.DEFAULT.customerCopies()).isEqualTo(1);
    assertThat(PrintOptions.DEFAULT.kitchenCopies()).isZero();
    assertThat(PrintOptions.DEFAULT.charset()).isEqualTo(ReceiptCharset.ASCII);
    assertThat(PrintOptions.DEFAULT.codeTable())
        .isEqualTo(PrinterProfile.HSPOS_HS_C830ULWB.defaultCodeTable());
    assertThat(PrintOptions.DEFAULT.receipt()).isEqualTo(ReceiptOptions.DEFAULT);
  }

  @Test
  void limits_areAccepted() {
    ReceiptOptions receipt =
        new ReceiptOptions(
            "x".repeat(PrintOptions.MAX_RECEIPT_TEXT_LENGTH), "", true, true, Set.of());

    PrintOptions options =
        new PrintOptions(
            AutoPrint.OFF, 0, PrintOptions.MAX_COPIES, ReceiptCharset.ASCII, 255, receipt);

    assertThat(options.kitchenCopies()).isEqualTo(PrintOptions.MAX_COPIES);
  }

  static Stream<Arguments> invalid() {
    return Stream.of(
        bad("autoPrint", o -> new PrintOptions(null, 1, 0, o.charset(), 16, o.receipt())),
        bad(
            "customerCopies",
            o -> new PrintOptions(o.autoPrint(), null, 0, o.charset(), 16, o.receipt())),
        bad(
            "customerCopies",
            o -> new PrintOptions(o.autoPrint(), -1, 0, o.charset(), 16, o.receipt())),
        bad(
            "kitchenCopies",
            o -> new PrintOptions(o.autoPrint(), 1, 6, o.charset(), 16, o.receipt())),
        bad("charset", o -> new PrintOptions(o.autoPrint(), 1, 0, null, 16, o.receipt())),
        bad("codeTable", o -> new PrintOptions(o.autoPrint(), 1, 0, o.charset(), 256, o.receipt())),
        bad("receipt", o -> new PrintOptions(o.autoPrint(), 1, 0, o.charset(), 16, null)),
        bad(
            "receipt.headerText",
            o ->
                new PrintOptions(
                    o.autoPrint(),
                    1,
                    0,
                    o.charset(),
                    16,
                    new ReceiptOptions(LONG, "", false, false, Set.of()))),
        bad(
            "receipt.headerText",
            o ->
                new PrintOptions(
                    o.autoPrint(),
                    1,
                    0,
                    o.charset(),
                    16,
                    new ReceiptOptions("", LONG, false, false, Set.of()))));
  }

  private static Arguments bad(String field, UnaryOperator<PrintOptions> build) {
    return Arguments.of(field, build);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalid")
  void constructor_invalidValue_isValidationFailure(
      String field, UnaryOperator<PrintOptions> build) {
    assertThatThrownBy(() -> build.apply(PrintOptions.DEFAULT))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> {
              assertThat(e.code()).isEqualTo(PlatformErrorCode.VALIDATION_FAILED);
              assertThat(e.getBody().getDetail()).startsWith(field);
            });
  }

  @Test
  void printerSettings_replaceAndOptions_roundTrip() {
    UUID location = UUID.randomUUID();
    PrinterSettings settings = new PrinterSettings(location, PrintOptions.DEFAULT);
    PrintOptions changed =
        new PrintOptions(
            AutoPrint.ON_ACCEPTED,
            2,
            1,
            ReceiptCharset.WINDOWS_1252,
            16,
            new ReceiptOptions(
                "Order online", "Thanks!", true, false, Set.of(ReceiptSection.ITEM_PRICES)));

    settings.replace(changed);

    assertThat(settings.getLocationId()).isEqualTo(location);
    assertThat(settings.options()).isEqualTo(changed);
    assertThat(settings.getVersion()).isZero();
  }
}
