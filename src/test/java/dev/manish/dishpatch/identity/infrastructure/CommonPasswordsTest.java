package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.TestData;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

class CommonPasswordsTest {

  private final CommonPasswords passwords = new CommonPasswords(CommonPasswords.LIST);

  @Test
  void check_listedPassword_isCompromisedWhateverTheCase() {
    assertThat(passwords.check("password1").isCompromised()).isTrue();
    assertThat(passwords.check("PassWord1").isCompromised()).isTrue();
  }

  @Test
  void check_unlistedPassword_isNotCompromised() {
    assertThat(passwords.check(TestData.password()).isCompromised()).isFalse();
  }

  @Test
  void check_commentLine_isIgnored() {
    assertThat(passwords.check("# MIT License").isCompromised()).isFalse();
  }

  @Test
  void load_blankLines_areSkipped() {
    String listed = TestData.password();
    CommonPasswords list =
        new CommonPasswords(
            new ByteArrayResource("\n  \n%s\n".formatted(listed).getBytes(StandardCharsets.UTF_8)));

    assertThat(list.check(listed.toLowerCase(Locale.ROOT)).isCompromised()).isTrue();
    assertThat(list.check("").isCompromised()).isFalse();
  }

  @Test
  void check_null_isNotCompromised() {
    assertThat(passwords.check(null).isCompromised()).isFalse();
  }

  @Test
  void load_emptyList_isRefused() {
    assertThatThrownBy(() ->
            new CommonPasswords(
                new ByteArrayResource("# only a comment\n".getBytes(StandardCharsets.UTF_8))))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void load_missingList_isRefused() {
    assertThatThrownBy(
            () -> new CommonPasswords(new ClassPathResource("identity/no-such-list.txt")))
        .isInstanceOf(UncheckedIOException.class);
  }
}
