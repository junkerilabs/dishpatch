package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.identity.infrastructure.AuditEntryRepository;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

class AuditLogTest {

  private final AuditEntryRepository entries = mock();
  private final AuditLog log = new AuditLog(entries);

  @Test
  void search_withTimeRange_passesTheRangeAndOrdersNewestFirst() {
    Instant from = Instant.parse("2027-01-01T00:00:00Z");
    Instant to = Instant.parse("2027-02-01T00:00:00Z");

    log.search(
        new AuditLog.Filter("SIGN_IN_FAILED", null, from, to),
        PageRequest.of(2, 20, Sort.by("action")));

    ArgumentCaptor<Pageable> page = ArgumentCaptor.captor();
    verify(entries).search(eq("SIGN_IN_FAILED"), isNull(), eq(from), eq(to), page.capture());
    assertThat(page.getValue().getPageNumber()).isEqualTo(2);
    assertThat(page.getValue().getPageSize()).isEqualTo(20);
    assertThat(page.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
  }

  @Test
  void search_withoutTimeRange_coversEveryEntry() {
    log.search(new AuditLog.Filter(null, null, null, null), PageRequest.of(0, 50));

    verify(entries)
        .search(
            isNull(),
            isNull(),
            eq(Instant.EPOCH),
            eq(Instant.parse("9999-01-01T00:00:00Z")),
            any(Pageable.class));
  }

  @Test
  void likePrefix_matchesThePrefixLiterally() {
    assertThat(AuditLog.likePrefix("a_b%c\\d:")).isEqualTo("a\\_b\\%c\\\\d:%");
  }

  @Test
  void recent_asksForTheNewestPageOfMatchingTargets() {
    when(entries.findForTargets(
            eq("LOCATION_FEE_PAYER_CHANGED"), eq("location_fee_payer"), eq("abc:%"), any()))
        .thenReturn(Page.empty());

    assertThat(log.recent("LOCATION_FEE_PAYER_CHANGED", "location_fee_payer", "abc:", 5)).isEmpty();
    ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
    verify(entries).findForTargets(any(), any(), any(), page.capture());
    assertThat(page.getValue().getPageSize()).isEqualTo(5);
    assertThat(page.getValue().getSort())
        .containsExactly(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
  }
}
