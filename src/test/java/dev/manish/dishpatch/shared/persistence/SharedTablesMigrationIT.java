package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Proves the constraints of the shared {@code tenants} table created by {@code
 * V2__create_tenants_and_outbox}. V40 dropped that migration's outbox table (ADR 0013). Each test
 * runs in a transaction that is rolled back, so tests do not see each other's rows.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
class SharedTablesMigrationIT {

  private static final OffsetDateTime LONG_AGO =
      OffsetDateTime.of(2000, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
  }

  private UUID insertTenant(String slug) {
    UUID id = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, :name)")
        .param("id", id)
        .param("slug", slug)
        .param("name", "Tenant " + slug)
        .update();
    return id;
  }

  @Nested
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class Tenants {

    @Test
    void insert_withRequiredColumns_appliesDefaults() {
      UUID id = insertTenant("pasta-place");

      var row =
          jdbc.sql("select status, version from tenants where id = :id")
              .param("id", id)
              .query((rs, n) -> rs.getString("status") + ":" + rs.getLong("version"))
              .single();

      assertThat(row).isEqualTo("ACTIVE:0");
    }

    @Test
    void insert_duplicateSlug_isRejected() {
      insertTenant("taco-stand");

      assertThatThrownBy(() -> insertTenant("taco-stand"))
          .isInstanceOf(DataIntegrityViolationException.class)
          .hasMessageContaining("uq_tenants_slug");
    }

    @Test
    void insert_slugWithUppercaseOrSpaces_isRejected() {
      assertThatThrownBy(() -> insertTenant("Taco Stand"))
          .isInstanceOf(DataIntegrityViolationException.class)
          .hasMessageContaining("ck_tenants_slug");
    }

    @Test
    void insert_blankName_isRejected() {
      assertThatThrownBy(() ->
              jdbc.sql("insert into tenants (id, slug, name) values (:id, 'blank-name', '  ')")
                  .param("id", UUID.randomUUID())
                  .update())
          .isInstanceOf(DataIntegrityViolationException.class)
          .hasMessageContaining("ck_tenants_name");
    }

    @Test
    void insert_unknownStatus_isRejected() {
      assertThatThrownBy(() ->
              jdbc.sql(
                      """
                      insert into tenants (id, slug, name, status)
                      values (:id, 'closed-shop', 'Closed shop', 'closed')
                      """)
                  .param("id", UUID.randomUUID())
                  .update())
          .isInstanceOf(DataIntegrityViolationException.class)
          .hasMessageContaining("ck_tenants_status");
    }

    @Test
    void update_anyColumn_refreshesUpdatedAt() {
      UUID id = UUID.randomUUID();
      jdbc.sql(
              """
              insert into tenants (id, slug, name, created_at, updated_at)
              values (:id, 'noodle-bar', 'Noodle', :longAgo, :longAgo)
              """)
          .param("id", id)
          .param("longAgo", LONG_AGO)
          .update();

      jdbc.sql("update tenants set name = 'Noodle bar' where id = :id").param("id", id).update();

      OffsetDateTime updatedAt =
          jdbc.sql("select updated_at from tenants where id = :id")
              .param("id", id)
              .query(OffsetDateTime.class)
              .single();
      assertThat(updatedAt).isAfter(LONG_AGO);
    }
  }
}
