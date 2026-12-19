package dev.manish.dishpatch.platform.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.jobs.ActiveTenantIds;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.support.WindowIterator;
import org.springframework.transaction.annotation.Transactional;

/** Pages through active tenants on the real schema. The test's transaction is rolled back. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
class ActiveTenantIdsServiceIT {

  @Autowired private ActiveTenantIds activeTenantIds;
  @Autowired private TenantRepository tenants;
  @Autowired private EntityManager entityManager;

  @Test
  void page_moreThanOnePage_returnsEveryActiveTenantOnceInIdOrder() {
    final List<UUID> active =
        IntStream.rangeClosed(1, 101)
            .mapToObj(i -> tenants.save(new Tenant("paged-" + i, "Paged " + i)).getId())
            .toList();
    Tenant suspended = tenants.save(new Tenant("paged-suspended", "Suspended"));
    entityManager.flush();
    suspended.suspend();
    entityManager.flush();

    var firstPage = activeTenantIds.page(ScrollPosition.keyset());
    List<UUID> all = new ArrayList<>();
    WindowIterator.of(activeTenantIds::page)
        .startingAt(ScrollPosition.keyset())
        .forEachRemaining(all::add);

    assertThat(firstPage.size()).isEqualTo(100);
    assertThat(firstPage.hasNext()).isTrue();
    assertThat(all).containsAll(active).doesNotContain(suspended.getId()).doesNotHaveDuplicates();
  }
}
