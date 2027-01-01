package dev.manish.dishpatch.notification.infrastructure;

import dev.manish.dishpatch.notification.domain.PhoneApp;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * The phones that get messages (KAN-371, KAN-414). Each is a signed-in person's, or a guest's for
 * one order. Registering is one statement, so two calls at once leave one row.
 */
@Repository
public class PushPhones {

  /** How many phones one person has; the ones used longest ago make room. */
  static final int MOST_PER_PERSON = 10;

  /** How many phones follow one guest's order. */
  static final int MOST_PER_ORDER = 5;

  private final TenantJdbc jdbc;

  /**
   * Creates the store.
   *
   * @param jdbc runs statements for the bound tenant
   */
  public PushPhones(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Registers a phone for the person who signed in on it. A phone someone else was signed in on
   * becomes theirs, under another id, so what the first person's app still removes is only their
   * own.
   *
   * @param userId the person
   * @param app the app they signed in to
   * @param pushToken what the push service calls the app on the phone
   * @return the phone's id, or empty when the account is gone
   */
  public Optional<UUID> ofPerson(UUID userId, PhoneApp app, String pushToken) {
    Optional<UUID> id =
        jdbc.sql(
                """
                insert into push_phones (id, tenant_id, app, push_token, user_id)
                select :id, u.tenant_id, :app, :pushToken, u.user_id
                  from identity_user_directory u
                 where u.tenant_id = :tenantId and u.user_id = :userId
                on conflict (tenant_id, push_token) where user_id is not null
                do update set id = case when push_phones.user_id = excluded.user_id
                                        then push_phones.id else excluded.id end,
                              user_id = excluded.user_id, app = excluded.app,
                              updated_at = now()
                returning id
                """)
            .param("id", UUID.randomUUID())
            .param("app", app.name())
            .param("pushToken", pushToken)
            .param("userId", userId)
            .query(UUID.class)
            .optional();
    keepNewest("user_id", userId, MOST_PER_PERSON);
    return id;
  }

  /**
   * Registers a guest's phone for one order.
   *
   * @param orderId the order
   * @param pushToken what the push service calls the restaurant's app on the phone
   * @return the phone's id
   */
  public UUID ofGuest(UUID orderId, String pushToken) {
    UUID id =
        jdbc.sql(
                """
                insert into push_phones (id, tenant_id, app, push_token, order_id)
                select :id, o.tenant_id, 'CUSTOMER', :pushToken, o.id
                  from orders o
                 where o.tenant_id = :tenantId and o.id = :orderId
                on conflict (tenant_id, order_id, push_token)
                do update set updated_at = now()
                returning id
                """)
            .param("id", UUID.randomUUID())
            .param("pushToken", pushToken)
            .param("orderId", orderId)
            .query(UUID.class)
            .single();
    keepNewest("order_id", orderId, MOST_PER_ORDER);
    return id;
  }

  private void keepNewest(String ownerColumn, UUID owner, int most) {
    jdbc.sql(
            """
            delete from push_phones
             where tenant_id = :tenantId
               and id in (select id from push_phones
                           where tenant_id = :tenantId and %s = :owner
                           order by updated_at desc, id
                          offset :most)
            """
                .formatted(ownerColumn))
        .param("owner", owner)
        .param("most", most)
        .update();
  }

  /**
   * The phones a person is signed in on.
   *
   * @param userId the person
   * @param app only those with this app
   * @return the phones
   */
  @BoundedResult("a person has at most ten phones")
  public List<Phone> of(UUID userId, PhoneApp app) {
    return of(List.of(userId), app);
  }

  /**
   * The phones that any of some people are signed in on.
   *
   * @param userIds the people
   * @param app only those with this app
   * @return the phones
   */
  @BoundedResult("at most ten phones for each person on one location's team")
  public List<Phone> of(Collection<UUID> userIds, PhoneApp app) {
    if (userIds.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            select id, push_token from push_phones
             where tenant_id = :tenantId and user_id in (:userIds) and app = :app
             order by id
            """)
        .param("userIds", userIds)
        .param("app", app.name())
        .query(Phone.class)
        .list();
  }

  /**
   * The phones that follow a guest's order.
   *
   * @param orderId the order
   * @return the phones
   */
  @BoundedResult("an order has at most five phones")
  public List<Phone> ofOrder(UUID orderId) {
    return jdbc.sql(
            """
            select id, push_token from push_phones
             where tenant_id = :tenantId and order_id = :orderId
             order by id
            """)
        .param("orderId", orderId)
        .query(Phone.class)
        .list();
  }

  /**
   * A person's phones for their account's export.
   *
   * @param userId the person
   * @return each phone's app and since when
   */
  @BoundedResult("a person has at most ten phones")
  public List<Registration> registrationsOf(UUID userId) {
    return jdbc.sql(
            """
            select app, created_at from push_phones
             where tenant_id = :tenantId and user_id = :userId
             order by created_at, id
            """)
        .param("userId", userId)
        .query((row, number) ->
            new Registration(
                PhoneApp.valueOf(row.getString("app")), row.getTimestamp("created_at").toInstant()))
        .list();
  }

  /**
   * Removes a phone. A phone that is gone already is no error.
   *
   * @param phoneId the phone, whose id only the app on it knows
   */
  public void remove(UUID phoneId) {
    jdbc.sql("delete from push_phones where tenant_id = :tenantId and id = :id")
        .param("id", phoneId)
        .update();
  }

  /**
   * Removes every phone a person is signed in on.
   *
   * @param userId the person
   */
  public void removeAllOf(UUID userId) {
    jdbc.sql("delete from push_phones where tenant_id = :tenantId and user_id = :userId")
        .param("userId", userId)
        .update();
  }

  /**
   * Removes every phone that follows a guest's order.
   *
   * @param orderId the order
   */
  public void removeAllOfOrder(UUID orderId) {
    jdbc.sql("delete from push_phones where tenant_id = :tenantId and order_id = :orderId")
        .param("orderId", orderId)
        .update();
  }

  /**
   * Removes phones that no longer have the app, from everything they were registered for.
   *
   * @param phoneIds the phones as they were when written to
   */
  public void removeDead(Collection<UUID> phoneIds) {
    if (phoneIds.isEmpty()) {
      return;
    }
    jdbc.sql(
            """
            delete from push_phones
             where tenant_id = :tenantId
               and push_token in (select push_token from push_phones
                                   where tenant_id = :tenantId and id in (:ids))
            """)
        .param("ids", phoneIds)
        .update();
  }

  /**
   * A phone to write to.
   *
   * @param id its id
   * @param pushToken what the push service calls the app on it
   */
  public record Phone(UUID id, String pushToken) {

    /** Leaves out the token, which is enough to write to the phone. */
    @Override
    public String toString() {
      return "Phone[id=%s]".formatted(id);
    }
  }

  /**
   * A phone in an account's export.
   *
   * @param app the app on it
   * @param registeredAt since when it gets messages
   */
  public record Registration(PhoneApp app, Instant registeredAt) {}
}
