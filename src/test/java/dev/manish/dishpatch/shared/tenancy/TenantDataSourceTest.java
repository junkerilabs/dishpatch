package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** What happens to a connection as it leaves the pool; {@code RowLevelSecurityIT} has the rest. */
@ExtendWith(MockitoExtension.class)
class TenantDataSourceTest {

  @Mock private DataSource pool;
  @Mock private Connection connection;
  @Mock private PreparedStatement statement;

  private TenantDataSource tenantDataSource;

  @BeforeEach
  void wrapPool() throws SQLException {
    tenantDataSource = new TenantDataSource(pool);
    given(connection.prepareStatement(anyString())).willReturn(statement);
  }

  @Test
  void connectionForAnotherLogin_namesTheTenantToo() throws SQLException {
    UUID tenant = UUID.randomUUID();
    given(pool.getConnection("reports", "")).willReturn(connection);

    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      assertThat(tenantDataSource.getConnection("reports", "")).isSameAs(connection);
    }

    verify(statement).setString(1, tenant.toString());
    verify(connection, never()).close();
  }

  @Test
  void connectionThatCannotBeGivenItsTenant_isClosedAndNotHandedOut() throws SQLException {
    SQLException refused = new SQLException("refused");
    given(pool.getConnection()).willReturn(connection);
    given(statement.execute()).willThrow(refused);

    assertThatThrownBy(tenantDataSource::getConnection).isSameAs(refused);

    verify(connection).close();
  }

  @Test
  void failedClose_doesNotHideWhyTheConnectionWasRefused() throws SQLException {
    SQLException refused = new SQLException("refused");
    SQLException closing = new SQLException("already broken");
    given(pool.getConnection()).willReturn(connection);
    given(statement.execute()).willThrow(refused);
    willThrow(closing).given(connection).close();

    assertThatThrownBy(tenantDataSource::getConnection)
        .isSameAs(refused)
        .hasSuppressedException(closing);
  }
}
