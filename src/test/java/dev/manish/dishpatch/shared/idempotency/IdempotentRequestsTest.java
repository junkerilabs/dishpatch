package dev.manish.dishpatch.shared.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

class IdempotentRequestsTest {

  private final TenantJdbc jdbc = mock(TenantJdbc.class);
  private final IdempotentRequests requests =
      new IdempotentRequests(jdbc, JsonMapper.builder().build());

  @Test
  void hash_ignoresPropertyAndMapOrder() {
    Map<String, Object> first = new LinkedHashMap<>();
    first.put("item", "momo");
    first.put("quantity", 2);
    Map<String, Object> second = new LinkedHashMap<>();
    second.put("quantity", 2);
    second.put("item", "momo");

    assertThat(requests.hash(first)).isEqualTo(requests.hash(second)).matches("[0-9a-f]{64}");
    assertThat(requests.hash(new Line("momo", 2))).isEqualTo(requests.hash(new Swapped(2, "momo")));
  }

  @Test
  void hash_changesWithTheBody() {
    assertThat(requests.hash(Map.of("item", "momo")))
        .isNotEqualTo(requests.hash(Map.of("item", "thukpa")))
        .isNotEqualTo(requests.hash(List.of("momo")));
  }

  @Test
  void withoutTransaction_isRefusedBeforeAnySql() {
    IdempotentRequest request =
        new IdempotentRequest(IdempotentOperation.CREATE_ORDER, "user-1", "key", Map.of());

    assertThatIllegalStateException()
        .isThrownBy(() -> requests.run(request, HttpStatus.CREATED, String.class, () -> "MS-1"));
    verifyNoInteractions(jdbc);
  }

  record Line(String item, int quantity) {}

  record Swapped(int quantity, String item) {}
}
