package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The guard against binding the tenant again, for the overloads the database test does not reach.
 */
// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class TenantJdbcTest {

  private static final String SQL = "select name from t where tenant_id = :tenantId";

  private final JdbcClient jdbc = mock();
  private final JdbcClient.StatementSpec statement =
      mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
  private final TenantJdbc tenantJdbc = new TenantJdbc(jdbc);

  @Test
  void otherParameters_inEveryForm_areBound() {
    when(jdbc.sql(SQL)).thenReturn(statement);

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      JdbcClient.StatementSpec spec =
          tenantJdbc
              .sql(SQL)
              .param("positional")
              .param(2, "indexed")
              .params(Map.of("status", "OPEN"))
              .params(List.of("a", "b"))
              .params("x", "y");

      assertThat(spec).isNotSameAs(statement);
    }

    verify(statement).param("positional");
    verify(statement).param(2, "indexed");
    verify(statement).params(Map.of("status", "OPEN"));
    verify(statement).params(List.of("a", "b"));
    verify(statement).params("x", "y");
  }

  @Test
  void tenantInParameterMap_isRefused() {
    when(jdbc.sql(SQL)).thenReturn(statement);

    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      JdbcClient.StatementSpec spec = tenantJdbc.sql(SQL);
      Map<String, Object> values = Map.of("status", "OPEN", "tenantId", UUID.randomUUID());

      assertThatIllegalArgumentException().isThrownBy(() -> spec.params(values));
    }
  }

  @Test
  void batchUpdate_bindsTheTenantIntoEveryRow() {
    JdbcClient.BatchSpec batch = mock(JdbcClient.BatchSpec.class, RETURNS_SELF);
    when(jdbc.sql(SQL)).thenReturn(statement);
    when(statement.batch()).thenReturn(batch);
    when(batch.update()).thenReturn(new int[] {1, 1});
    UUID tenantId = UUID.randomUUID();

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      assertThat(tenantJdbc.batchUpdate(SQL, List.of(Map.of("name", "a"), Map.of("name", "b"))))
          .containsExactly(1, 1);
    }

    verify(batch).entry(Map.of("name", "a", "tenantId", tenantId));
    verify(batch).entry(Map.of("name", "b", "tenantId", tenantId));
  }
}
