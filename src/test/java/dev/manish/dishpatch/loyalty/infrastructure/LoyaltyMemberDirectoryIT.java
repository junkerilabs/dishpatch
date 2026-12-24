package dev.manish.dishpatch.loyalty.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The loyalty module's published view (ADR 0002, KAN-318) tells who is a member, and no more. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LoyaltyMemberDirectoryIT {

  @Autowired private JdbcClient jdbc;

  @Test
  void view_showsNoPoints_andIsReadOnlyForTheApplication() {
    assertThat(
            jdbc.sql(
                    """
                    select column_name from information_schema.columns
                     where table_schema = 'public' and table_name = 'loyalty_member_directory'
                     order by ordinal_position
                    """)
                .query(String.class)
                .list())
        .containsExactly("user_id", "tenant_id");
    assertThat(privilege("SELECT")).isTrue();
    assertThat(privilege("INSERT, UPDATE, DELETE")).isFalse();
  }

  private boolean privilege(String privileges) {
    return jdbc.sql("select has_table_privilege('loyalty_member_directory', :privileges)")
        .param("privileges", privileges)
        .query(Boolean.class)
        .single();
  }
}
