package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.Map;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;

class RuntimeLoginPlaceholderTest {

  @Test
  void customize_addsTheApplicationLoginAndKeepsOtherPlaceholders() {
    FluentConfiguration configuration =
        new FluentConfiguration().placeholders(Map.of("other", "x"));

    placeholderFor("dishpatch_app").customize(configuration);

    assertThat(configuration.getPlaceholders())
        .containsEntry(DatabaseConfiguration.RUNTIME_ROLE_PLACEHOLDER, "dishpatch_app")
        .containsEntry("other", "x");
  }

  @Test
  void customize_loginWithQuote_doublesItForTheSqlLiteral() {
    FluentConfiguration configuration = new FluentConfiguration();

    placeholderFor("o'brien_app").customize(configuration);

    assertThat(configuration.getPlaceholders())
        .containsEntry(DatabaseConfiguration.RUNTIME_ROLE_PLACEHOLDER, "o''brien_app");
  }

  @Test
  void customize_withoutLogin_refusesToMigrate() {
    FlywayConfigurationCustomizer customizer = placeholderFor(" ");
    FluentConfiguration configuration = new FluentConfiguration();

    assertThatIllegalStateException()
        .isThrownBy(() -> customizer.customize(configuration))
        .withMessageContaining("DATABASE_USERNAME");
  }

  private static FlywayConfigurationCustomizer placeholderFor(String login) {
    return new DatabaseConfiguration()
        .runtimeLoginPlaceholder(
            new JdbcConnectionDetails() {
              @Override
              public String getJdbcUrl() {
                return "jdbc:postgresql://db/dishpatch";
              }

              @Override
              public String getUsername() {
                return login;
              }

              @Override
              public String getPassword() {
                return "unused";
              }
            });
  }
}
