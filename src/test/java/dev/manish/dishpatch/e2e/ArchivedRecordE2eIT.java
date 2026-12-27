package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.order.TestOrders;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;

/** An old order is archived, an operator finds it by its number and puts it back (KAN-188). */
class ArchivedRecordE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private ApplicationContext beans;
  @Autowired private JdbcClient jdbc;
  @Autowired private SchemaOwner schemaOwner;

  @Test
  void operatorFindsArchivedOrder_andPutsItBackForTheRestaurant() {
    Tenant tenant = newTenant();
    UUID order = archivedOrder(tenant, "OLD-1001");
    ApiSession owner = browser(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    owner.signIn(ownerEmail, PASSWORD);
    String orderPath = "/api/v1/orders/%s".formatted(order);
    owner.get(orderPath).expectStatus().isNotFound();

    String path = "/api/v1/platform/tenants/%s/archived-records".formatted(tenant.getId());
    ApiSession support = operator(tenant, OperatorRole.SUPPORT);
    support
        .get("%s?kind=ORDER&reference=OLD-1001".formatted(path))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].id")
        .isEqualTo(order.toString())
        .jsonPath("$.content[0].reference")
        .isEqualTo("OLD-1001")
        .jsonPath("$.content[0].anonymized")
        .isEqualTo(false)
        .jsonPath("$.content[0].restoredUntil")
        .doesNotExist()
        .jsonPath("$.nextCursor")
        .doesNotExist();
    support
        .get("%s?reference=OLD-9999".formatted(path))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(0);
    support.get("%s?cursor=nope".formatted(path)).expectStatus().isBadRequest();
    String restoration = "%s/%s/restoration".formatted(path, order);
    support.post(restoration, null).expectStatus().isForbidden();

    ApiSession admin = operator(tenant, OperatorRole.ADMIN);
    admin
        .post("%s/%s/restoration".formatted(path, UUID.randomUUID()), null)
        .expectStatus()
        .isNotFound();
    admin
        .post(restoration, null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.restoredUntil")
        .isNotEmpty();

    owner
        .get(orderPath)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orderNumber")
        .isEqualTo("OLD-1001");
  }

  private UUID archivedOrder(Tenant tenant, String number) {
    UUID location = TestLocations.insert(jdbc, tenant.getId());
    UUID order = TestOrders.place(beans, tenant.getId(), location, number);
    jdbc.sql(
            """
            update orders set status = 'PICKED_UP', placed_at = now() - interval '5 years'
             where id = ?
            """)
        .param(order)
        .update();
    jdbc.sql(
            """
            insert into sales_days (id, tenant_id, location_id, day, time_zone, stale)
            select gen_random_uuid(), o.tenant_id, o.location_id,
                   cast(o.placed_at at time zone l.time_zone as date), l.time_zone, false
              from orders o join locations l on l.id = o.location_id
             where o.id = ?
            """)
        .param(order)
        .update();
    schemaOwner
        .jdbc()
        .sql("select archive_orders(interval '4 years', 1000, false)")
        .query(Integer.class)
        .single();
    return order;
  }

  private ApiSession operator(Tenant tenant, OperatorRole role) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), TestData.fullName(), role));
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(email, PASSWORD);
    return operator;
  }
}
