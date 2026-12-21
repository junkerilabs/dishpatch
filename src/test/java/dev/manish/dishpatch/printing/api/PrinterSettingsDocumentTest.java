package dev.manish.dishpatch.printing.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.api.PrinterSettingsController.ReceiptDocument;
import dev.manish.dishpatch.printing.domain.ReceiptOptions;
import org.junit.jupiter.api.Test;

class PrinterSettingsDocumentTest {

  @Test
  void receipt_leftOutTextsAndSections_meanNone() {
    assertThat(new ReceiptDocument(null, null, false, false, null).toOptions())
        .isEqualTo(ReceiptOptions.DEFAULT);
  }
}
