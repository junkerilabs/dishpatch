package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

class CommonPasswordsTest {

  private final CommonPasswords passwords = new CommonPasswords(CommonPasswords.LIST);

  @Test
  void check_listedPassword_isCompromisedWhateverTheCase() {
    assertThat(passwords.check("password1").isCompromised()).isTrue();
    assertThat(passwords.check("PassWord1").isCompromised()).isTrue();
  }

  @Test
  void check_unlistedPassword_isNotCompromised() {
    assertThat(passwords.check("tangerine-octopus-ledger").isCompromised()).isFalse();
  }

  @Test
  void check_commentLine_isIgnored() {
    assertThat(passwords.check("# MIT License").isCompromised()).isFalse();
  }

  @Test
  void load_emptyList_isRefused() {
    assertThatThrownBy(() ->
            new CommonPasswords(
                new ByteArrayResource("# only a comment\n".getBytes(StandardCharsets.UTF_8))))
        .isInstanceOf(IllegalStateException.class);
  }
}
