package dev.manish.dishpatch.shared.media;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ShownImageTest {

  private static final ShownImage UPLOADED =
      ShownImage.of(new StoredImage("t/a.png", "https://p.example/t/a.png", "image/png", 1, 1, 1));

  @Test
  void at_theSameAddress_keepsTheUpload() {
    ShownImage same = UPLOADED.at("https://p.example/t/a.png");

    assertThat(same).isEqualTo(UPLOADED);
    assertThat(UPLOADED.uploadReplacedBy(same)).isEmpty();
  }

  @Test
  void at_anotherAddressOrNone_letsTheUploadGo() {
    assertThat(UPLOADED.uploadReplacedBy(UPLOADED.at("https://elsewhere.example/b.png")))
        .contains("t/a.png");
    assertThat(UPLOADED.uploadReplacedBy(UPLOADED.at(null))).contains("t/a.png");
  }

  @Test
  void uploadReplacedBy_aWebAddress_deletesNothing() {
    ShownImage linked = ShownImage.none().at("https://elsewhere.example/b.png");

    assertThat(linked.uploadReplacedBy(UPLOADED)).isEmpty();
    assertThat(ShownImage.none().uploadReplacedBy(UPLOADED)).isEmpty();
  }
}
