package dev.manish.dishpatch.shared.tenancy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Tells the database which tenant each connection acts for, so its row-level security policies hold
 * the connection to that tenant's rows (KAN-181).
 *
 * <p>The tenant bound in {@link TenantContext}, or none, is written to the connection's {@code
 * dishpatch.tenant_id} setting every time the pool hands a connection out. So nothing has to be
 * cleared when it goes back: no one can take a pooled connection without setting it again first.
 * Neither Spring nor the pool can run a statement with a changing value at that point, which is why
 * this class exists. {@code set_config} and the policies are PostgreSQL only.
 */
public final class TenantDataSource extends DelegatingDataSource {

  private static final String SET_TENANT = "SELECT set_config('dishpatch.tenant_id', ?, false)";

  /**
   * Wraps a connection pool.
   *
   * @param pool the pool
   */
  public TenantDataSource(DataSource pool) {
    super(pool);
  }

  @Override
  public Connection getConnection() throws SQLException {
    return forCurrentTenant(super.getConnection());
  }

  @Override
  public Connection getConnection(String username, String password) throws SQLException {
    return forCurrentTenant(super.getConnection(username, password));
  }

  private static Connection forCurrentTenant(Connection connection) throws SQLException {
    try (PreparedStatement setTenant = connection.prepareStatement(SET_TENANT)) {
      setTenant.setString(1, TenantContext.current().map(Object::toString).orElse(""));
      setTenant.execute();
      return connection;
    } catch (SQLException | RuntimeException error) {
      // Without its tenant the connection must not be used.
      try {
        connection.close();
      } catch (SQLException closing) {
        error.addSuppressed(closing);
      }
      throw error;
    }
  }
}
