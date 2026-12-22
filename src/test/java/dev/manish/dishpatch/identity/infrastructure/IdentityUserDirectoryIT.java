package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * The identity module's published view for other modules (ADR 0002): only who a user is, read-only
 * for the application's login.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
class IdentityUserDirectoryIT {

  private static final String VIEW = "identity_user_directory";

  @Autowired private JdbcClient jdbc;

  @Test
  void view_showsOnlyWhoTheUserIs_andNothingAboutSigningIn() {
    assertThat(
            jdbc.sql(
                    """
                    select column_name from information_schema.columns
                     where table_schema = 'public' and table_name = :view
                     order by ordinal_position
                    """)
                .param("view", VIEW)
                .query(String.class)
                .list())
        .containsExactly("user_id", "tenant_id", "name", "email", "active");
  }

  @Test
  void view_isReadOnlyForTheApplication() {
    assertThat(privilege("SELECT")).isTrue();
    assertThat(privilege("INSERT")).isFalse();
    assertThat(privilege("UPDATE")).isFalse();
    assertThat(privilege("DELETE")).isFalse();
  }

  @Test
  void view_marksDisabledAccounts_andShowsChangedDetails() {
    UUID tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, 'Directory')")
        .param("id", tenantId)
        .param("slug", "dir-%s".formatted(TestData.hex(8)))
        .update();
    UUID userId = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', 'Ana Lee')
            """)
        .param("id", userId)
        .param("tenantId", tenantId)
        .param("email", TestData.email())
        .update();
    assertThat(active(userId)).isTrue();

    String erased = "erased-%s@example.invalid".formatted(TestData.hex(8));
    jdbc.sql(
            """
            update users set status = 'DISABLED', name = 'Former customer', email = :email
             where id = :id
            """)
        .param("id", userId)
        .param("email", erased)
        .update();

    assertThat(active(userId)).isFalse();
    assertThat(
            jdbc.sql("select name || ' ' || email from identity_user_directory where user_id = :id")
                .param("id", userId)
                .query(String.class)
                .single())
        .isEqualTo("Former customer %s".formatted(erased));
  }

  private boolean privilege(String privilege) {
    return jdbc.sql("select has_table_privilege(:view, :privilege)")
        .param("view", VIEW)
        .param("privilege", privilege)
        .query(Boolean.class)
        .single();
  }

  private boolean active(UUID userId) {
    return jdbc.sql("select active from identity_user_directory where user_id = :id")
        .param("id", userId)
        .query(Boolean.class)
        .single();
  }
}
