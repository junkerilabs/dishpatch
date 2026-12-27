package dev.manish.dishpatch.shared.tenancy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * <p>The returned statement refuses to bind {@code :tenantId} again, through {@code param}, {@code
 * params(Map)} or {@code paramSource}, so the bound tenant cannot be swapped for another. {@code
 * paramSource} and {@code batch} are refused outright; bind values one by one, or run a batch
 * through {@link #batchUpdate(String, List)}, which binds the tenant into every row itself.
 *
 * <p>Known shortcut: the check proves the predicate is in the SQL, not that it limits every row. A
 * top-level {@code OR}, or an {@code UPDATE} that sets {@code tenant_id}, still reaches other
 * tenants' rows. So keep {@code OR} inside parentheses, never write {@code tenant_id}, and give
 * each raw query a cross-tenant test. PostgreSQL's row-level security is the second guard (KAN-181,
 * {@link TenantDataSource}): while a tenant is bound, other tenants' rows stay out of reach.
 *
 * <p>System work that belongs to no tenant, such as a nightly cleanup, uses {@link
 * #acrossTenants(String)} instead. It runs only while no tenant is bound, so request handling,
 * which always has one, cannot reach it.
 *
 * <pre>{@code
 * tenantJdbc.sql("select count(*) from orders where tenant_id = :tenantId and status = :status")
 *     .param("status", "OPEN")
 *     .query(Long.class)
 *     .single();
 *
 * tenantJdbc.batchUpdate(
 *     "update orders set status = :status where tenant_id = :tenantId and id = :id",
 *     List.of(Map.of("id", first, "status", "READY"), Map.of("id", second, "status", "READY")));
 * }</pre>
 */
@Component
public class TenantJdbc {

  /** The named parameter the SQL compares {@code tenant_id} with. */
  public static final String TENANT_PARAMETER = "tenantId";

  private static final Pattern TENANT_PREDICATE =
      Pattern.compile("\\b(?i:tenant_id)\\s*=\\s*:" + TENANT_PARAMETER + "\\b");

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
   * @return the statement with {@code :tenantId} bound; bind the other parameters and run it.
   *     Binding {@code :tenantId} again throws {@link IllegalArgumentException}
   * @throws IllegalArgumentException if the SQL does not compare {@code tenant_id} with {@code
   *     :tenantId}
   * @throws IllegalStateException if no tenant is bound
   */
  public JdbcClient.StatementSpec sql(String sql) {
    requireTenantPredicate(sql);
    return refusingTenantOverride(jdbc.sql(sql).param(TENANT_PARAMETER, TenantContext.require()));
  }

  /**
   * Runs one statement once for each row, for the current tenant, as one JDBC batch. The driver
   * sends the whole batch together, so a batch of plain single-row statements costs about one round
   * trip, with no database-specific SQL.
   *
   * @param sql SQL that compares {@code tenant_id} with {@code :tenantId}, with named parameters
   *     for every other value
   * @param rows each row's named parameters; wrap a value whose SQL type the driver cannot tell
   *     from a {@code null} in {@link org.springframework.jdbc.core.SqlParameterValue}
   * @return the update count for each row
   * @throws IllegalArgumentException if the SQL does not compare {@code tenant_id} with {@code
   *     :tenantId}, or a row binds {@code :tenantId} itself
   * @throws IllegalStateException if no tenant is bound
   */
  public int[] batchUpdate(String sql, List<? extends Map<String, ?>> rows) {
    requireTenantPredicate(sql);
    UUID tenantId = TenantContext.require();
    if (rows.isEmpty()) {
      return new int[0];
    }
    JdbcClient.BatchSpec batch = jdbc.sql(sql).batch();
    for (Map<String, ?> row : rows) {
      if (row.containsKey(TENANT_PARAMETER)) {
        throw new IllegalArgumentException(
            "TenantJdbc binds :%s itself; bind other parameters only".formatted(TENANT_PARAMETER));
      }
      Map<String, Object> entry = new HashMap<>(row);
      entry.put(TENANT_PARAMETER, tenantId);
      batch.entry(entry);
    }
    return batch.update();
  }

  private static void requireTenantPredicate(String sql) {
    if (!TENANT_PREDICATE.matcher(sql).find()) {
      throw new IllegalArgumentException(
          "SQL on tenant-owned tables must compare tenant_id with :%s".formatted(TENANT_PARAMETER));
    }
  }

  /**
   * Starts a statement for system work that spans every tenant, such as removing expired rows. Keep
   * it to rows no tenant can still use, and give each statement a test.
   *
   * @param sql the SQL, with every value passed as a parameter
   * @return the statement; bind the parameters and run it
   * @throws IllegalStateException if a tenant is bound, since tenant work goes through {@link
   *     #sql(String)}
   */
  public JdbcClient.StatementSpec acrossTenants(String sql) {
    if (TenantContext.current().isPresent()) {
      throw new IllegalStateException(
          "Cross-tenant SQL runs only with no tenant bound; use sql() for tenant work");
    }
    return jdbc.sql(sql);
  }

  // Spring's StatementSpec lets a later param() replace an earlier one, so the tenant is guarded
  // by a JDK proxy that keeps the whole Spring API and returns itself where Spring would chain.
  // Identity is the point: only Spring's own chaining return is swapped for the proxy.
  @SuppressWarnings("ReferenceEquality")
  private static JdbcClient.StatementSpec refusingTenantOverride(
      JdbcClient.StatementSpec statement) {
    return (JdbcClient.StatementSpec)
        Proxy.newProxyInstance(
            TenantJdbc.class.getClassLoader(),
            new Class<?>[] {JdbcClient.StatementSpec.class},
            (proxy, method, args) -> {
              if (bindsTenantAgain(method.getName(), args)) {
                throw new IllegalArgumentException(
                    "TenantJdbc binds :"
                        + TENANT_PARAMETER
                        + " itself; bind other parameters only");
              }
              Object result;
              try {
                result = method.invoke(statement, args);
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
              return result == statement ? proxy : result;
            });
  }

  /**
   * Tells whether a {@code StatementSpec} call would replace the bound tenant.
   *
   * @param method the called method's name
   * @param args the call's arguments
   * @return true for {@code param} or {@code params(Map)} naming {@code tenantId}, and for {@code
   *     paramSource} and {@code batch}, whose values are not checked
   */
  private static boolean bindsTenantAgain(String method, Object[] args) {
    return switch (method) {
      case "param" -> args.length >= 2 && TENANT_PARAMETER.equals(args[0]);
      // Every params overload takes exactly one argument, so only its type needs checking.
      case "params" -> args[0] instanceof Map<?, ?> map && map.containsKey(TENANT_PARAMETER);
      case "paramSource", "batch" -> true;
      default -> false;
    };
  }
}
