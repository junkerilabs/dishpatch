package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.DishpatchApplication;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Starts the real application with each server command's profile, as the server runs them, so a
 * bean that needs the web application can't stop the commands again (staging, Dec 24: the
 * create-operator command failed to start because a filter needed Spring MVC). The commands run
 * against this context's test database, one after the other: the first operator is created, then
 * their authenticator is reset.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class OperatorCommandsStartIT {

  @TempDir Path dir;

  @Autowired private JdbcConnectionDetails database;
  @Autowired private FlywayConnectionDetails migrations;
  @Autowired private SchemaOwner owner;

  private final String email = TestData.email();

  @AfterEach
  void removeOperator() {
    owner.jdbc().sql("delete from platform_operators where email = ?").param(email).update();
  }

  @Test
  void createOperatorThenResetAuthenticator_runAsCommands_startWithoutTheWebApplication()
      throws IOException {
    Path passwordFile = dir.resolve("password");
    Files.writeString(passwordFile, TestData.password() + "\n", StandardCharsets.UTF_8);

    run(
        OperatorSetupConfiguration.PROFILE,
        "--dishpatch.operator-setup.email=%s".formatted(email),
        "--dishpatch.operator-setup.name=Staging operator",
        "--dishpatch.operator-setup.password-file=%s".formatted(passwordFile));
    assertThat(operatorCount()).isOne();

    run(
        OperatorAuthenticatorResetConfiguration.PROFILE,
        "--dishpatch.operator-reset.email=%s".formatted(email));
    assertThat(operatorCount()).isOne();
  }

  /**
   * Runs the application with a command's profile until the command stops it, as the server does
   * with {@code docker compose run}. Startup or the command failing throws here.
   */
  private void run(String profile, String... commandArguments) {
    // Command-line arguments, which outrank the test settings files, as the server's do.
    List<String> arguments =
        new ArrayList<>(
            List.of(
                "--spring.datasource.url=%s".formatted(database.getJdbcUrl()),
                "--spring.datasource.username=%s".formatted(database.getUsername()),
                "--spring.datasource.password=%s".formatted(database.getPassword()),
                "--spring.flyway.url=%s".formatted(migrations.getJdbcUrl()),
                "--spring.flyway.user=%s".formatted(migrations.getUsername()),
                "--spring.flyway.password=%s".formatted(migrations.getPassword())));
    arguments.addAll(List.of(commandArguments));
    new SpringApplicationBuilder(DishpatchApplication.class)
        .profiles(profile)
        .run(arguments.toArray(String[]::new));
  }

  private int operatorCount() {
    return owner
        .jdbc()
        .sql("select count(*) from platform_operators where email = ?")
        .param(email)
        .query(Integer.class)
        .single();
  }
}
