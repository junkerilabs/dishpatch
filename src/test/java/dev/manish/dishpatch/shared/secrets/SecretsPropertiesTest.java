package dev.manish.dishpatch.shared.secrets;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.ThrowawayKeysets;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;

class SecretsPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(SecretCipher.class);

  @Test
  void startup_withKeyset_succeeds() {
    runner
        .withPropertyValues("dishpatch.secrets.keyset=" + ThrowawayKeysets.generate())
        .run(context -> assertThat(context).hasNotFailed().hasSingleBean(SecretCipher.class));
  }

  @Test
  void startup_withoutKeyset_fails() {
    runner
        .withPropertyValues("dishpatch.secrets.keyset=")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void startup_withPlaceholderKeyset_fails() {
    runner
        .withPropertyValues("dishpatch.secrets.keyset=replace-with-tink-keyset-json")
        .run(context -> assertThat(context).hasFailed());
  }
}
