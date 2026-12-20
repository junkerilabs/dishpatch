package dev.manish.dishpatch.shared.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.lang.reflect.Method;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TenantKeyGeneratorTest {

  private final TenantKeyGenerator generator = new TenantKeyGenerator();

  @Test
  void generate_sameArgumentsInTwoTenants_givesDifferentKeys() throws Exception {
    Method method = Object.class.getMethod("toString");
    UUID id = UUID.randomUUID();

    Object first = keyIn(UUID.randomUUID(), method, id);
    Object second = keyIn(UUID.randomUUID(), method, id);

    assertThat(first).isNotEqualTo(second);
  }

  @Test
  void generate_sameTenantAndArguments_givesEqualKeys() throws Exception {
    Method method = Object.class.getMethod("toString");
    UUID tenant = UUID.randomUUID();
    UUID id = UUID.randomUUID();

    assertThat(keyIn(tenant, method, id)).isEqualTo(keyIn(tenant, method, id));
  }

  @Test
  void generate_noTenantBound_throws() throws Exception {
    Method method = Object.class.getMethod("toString");

    assertThatThrownBy(() -> generator.generate(this, method, "x"))
        .isInstanceOf(RuntimeException.class);
  }

  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private Object keyIn(UUID tenant, Method method, Object... params) {
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      return generator.generate(this, method, params);
    }
  }
}
