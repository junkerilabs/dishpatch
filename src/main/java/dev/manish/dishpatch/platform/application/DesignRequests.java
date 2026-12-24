package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.OwnerContacts.OwnerContact;
import dev.manish.dishpatch.platform.DesignRequestNotices;
import dev.manish.dishpatch.platform.DesignRequestSent;
import dev.manish.dishpatch.platform.domain.DesignRequest;
import dev.manish.dishpatch.platform.domain.DesignRequestStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantErrorCode;
import dev.manish.dishpatch.platform.infrastructure.DesignRequestRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owners ask Dishpatch for design changes and operators work through them (KAN-312). Both sending
 * one and marking it done are kept in the restaurant's own audit log.
 */
public class DesignRequests implements DesignRequestNotices {

  private static final String TARGET = "design_request";

  private final TenantRepository tenants;
  private final TenantLifecycle lifecycle;
  private final DesignRequestRepository requests;
  private final OwnerContacts owners;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param tenants the tenant table
   * @param lifecycle loads tenants for operators
   * @param requests the design request table
   * @param owners names the owner who sends a request
   * @param events where the audit events and the new request are published
   * @param transactions runs an operator's change once the tenant is bound
   * @param clock when a request is done
   */
  public DesignRequests(
      TenantRepository tenants,
      TenantLifecycle lifecycle,
      DesignRequestRepository requests,
      OwnerContacts owners,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.tenants = tenants;
    this.lifecycle = lifecycle;
    this.requests = requests;
    this.owners = owners;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Sends a request to Dishpatch and tells the operators.
   *
   * @param ownerId the signed-in owner
   * @param note what they ask for
   * @return the open request
   * @throws DomainException with {@code DESIGN_REQUEST_LIMIT_REACHED} when the restaurant already
   *     has the most open requests it may, or {@code NOT_FOUND} when the owner's account is gone
   */
  @Transactional
  public DesignRequest send(UUID ownerId, String note) {
    // The lock makes two requests at once count each other.
    Tenant tenant = tenants.findLockedById(TenantContext.require()).orElseThrow();
    if (requests.countByTenantIdAndDoneAtIsNull(tenant.getId())
        >= DesignRequest.MAX_OPEN_PER_TENANT) {
      throw new DomainException(
          TenantErrorCode.DESIGN_REQUEST_LIMIT_REACHED,
          "A restaurant may have %d open design requests"
              .formatted(DesignRequest.MAX_OPEN_PER_TENANT));
    }
    // The account can be gone or no owner's since the token was issued.
    OwnerContact owner =
        owners
            .activeOwner(ownerId)
            .orElseThrow(() ->
                new DomainException(PlatformErrorCode.NOT_FOUND, "The sender is no active owner"));
    DesignRequest saved = requests.saveAndFlush(new DesignRequest(tenant, note, owner.name()));
    audit("DESIGN_REQUEST_SENT", saved);
    events.publishEvent(new DesignRequestSent(saved.getId()));
    return saved;
  }

  /**
   * Pages the bound restaurant's own requests.
   *
   * @param pageable the page and order
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<DesignRequest> own(Pageable pageable) {
    return requests.findByTenantId(TenantContext.require(), pageable);
  }

  /**
   * Pages every restaurant's open requests, for operators.
   *
   * @param pageable the page and order
   * @return one page
   */
  @Transactional(readOnly = true)
  public Page<DesignRequest> allOpen(Pageable pageable) {
    return requests.findByDoneAtIsNull(pageable);
  }

  /**
   * Pages one restaurant's requests, for operators.
   *
   * @param tenantId the restaurant
   * @param pageable the page and order
   * @return one page
   * @throws DomainException with {@code NOT_FOUND} when there is no such tenant
   */
  @Transactional(readOnly = true)
  public Page<DesignRequest> of(UUID tenantId, Pageable pageable) {
    return requests.findByTenantId(lifecycle.load(tenantId).getId(), pageable);
  }

  /**
   * Marks a request done. A request that is already done stays as it is.
   *
   * @param tenantId the restaurant
   * @param requestId the request
   * @return the request, done
   * @throws DomainException with {@code NOT_FOUND} when the restaurant has no such request
   */
  @SuppressWarnings("try")
  public DesignRequest markDone(UUID tenantId, UUID requestId) {
    lifecycle.load(tenantId);
    // Bound before the transaction starts, so the change lands in the restaurant's audit log.
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transactions.execute(status -> {
        DesignRequest request =
            requests
                .findLockedByIdAndTenantId(requestId, tenantId)
                .orElseThrow(() ->
                    new DomainException(
                        PlatformErrorCode.NOT_FOUND, "No design request %s".formatted(requestId)));
        if (request.markDone(clock.instant())) {
          audit("DESIGN_REQUEST_DONE", request);
        }
        return requests.findWithTenantById(requestId).orElseThrow();
      });
    }
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<DesignRequestNotice> open(UUID designRequestId) {
    return requests
        .findWithTenantById(designRequestId)
        .filter(request -> request.getStatus() == DesignRequestStatus.OPEN)
        .map(request ->
            new DesignRequestNotice(
                request.getTenant().getName(), request.getSentBy(), request.getNote()));
  }

  private void audit(String action, DesignRequest request) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, TARGET, request.getId().toString()));
  }
}
