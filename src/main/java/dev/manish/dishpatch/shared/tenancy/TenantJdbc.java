package dev.manish.dishpatch.shared.tenancy;

import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Raw SQL on tenant-owned tables, with the current tenant always bound.
 *
 * <p>Hibernate filters JPA queries by tenant on its own, but SQL run through {@link JdbcClient} is
 * not seen by Hibernate. This helper makes the tenant part of every such statement: the SQL must
 * compare {@code tenant_id} with the {@code :tenantId} parameter, and the helper binds that
 * parameter to {@link TenantContext#require()}. Pass every other value as a named parameter too;
 * never build SQL from strings. Module code uses this class rather than {@code JdbcClient}, which
 * an ArchUnit rule enforces.
 *
 * <pre>{@code
 * tenantJdbc.sql("select count(*) from orders where tenant_id = :tenantId and status = :status")
 *     .param("status", "OPEN")
 *     .query(Long.class)
 *     .single();
 * }</pre>
 */
@Component
public class TenantJdbc {

  /** The named parameter the SQL compares {@code tenant_id} with. */
  public static final String TENANT_PARAMETER = "tenantId";

  private static final Pattern TENANT_PREDICATE =
      Pattern.compile("tenant_id\\s*=\\s*:" + TENANT_PARAMETER + "\\b");

  private final JdbcClient jdbc;

  /**
   * Creates the helper.
   *
   * @param jdbc the application's JDBC client
   */
  public TenantJdbc(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Starts a statement for the current tenant.
   *
   * @param sql SQL that compares {@code tenant_id} with {@code :tenantId}, with named parameters
   *     for every other value
   * @return the statement with {@code :tenantId} bound; bind the other parameters and run it
   * @throws IllegalArgumentException if the SQL does not compare {@code tenant_id} with {@code
   *     :tenantId}
   * @throws IllegalStateException if no tenant is bound
   */
  public JdbcClient.StatementSpec sql(String sql) {
    if (!TENANT_PREDICATE.matcher(sql).find()) {
      throw new IllegalArgumentException(
          "SQL on tenant-owned tables must compare tenant_id with :" + TENANT_PARAMETER);
    }
    return jdbc.sql(sql).param(TENANT_PARAMETER, TenantContext.require());
  }
}
