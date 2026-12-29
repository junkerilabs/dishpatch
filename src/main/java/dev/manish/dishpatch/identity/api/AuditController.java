package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.AuditLog;
import dev.manish.dishpatch.identity.application.AuditLog.OperatorNote;
import dev.manish.dishpatch.identity.domain.ActorType;
import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.shared.security.AuditEvent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PagedModel;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The tenant's security audit log, for its owners (KAN-176). */
@RestController
@RequestMapping("/api/v1/audit-events")
public class AuditController {

  private final AuditLog auditLog;

  /**
   * Creates the controller.
   *
   * @param auditLog reads the log
   */
  public AuditController(AuditLog auditLog) {
    this.auditLog = auditLog;
  }

  /**
   * Pages the tenant's audit entries, newest first.
   *
   * @param action only this action
   * @param actorId only entries by this user
   * @param from only entries at or after this time
   * @param to only entries before this time
   * @param pageable the page number and size; any sort is ignored
   * @return one page of entries
   */
  @GetMapping
  @PreAuthorize("hasRole('OWNER')")
  @Operation(summary = "Page the tenant's security audit log, newest first")
  public PagedModel<AuditEventResponse> listAuditEvents(
      @Parameter(description = "Only this action, such as SIGN_IN_FAILED")
          @RequestParam(required = false)
          String action,
      @Parameter(description = "Only entries by this user") @RequestParam(required = false)
          UUID actorId,
      @Parameter(description = "Only entries at or after this time") @RequestParam(required = false)
          Instant from,
      @Parameter(description = "Only entries before this time") @RequestParam(required = false)
          Instant to,
      @ParameterObject Pageable pageable) {
    return new PagedModel<>(
        auditLog
            .search(new AuditLog.Filter(action, actorId, from, to), pageable)
            .map(entry ->
                AuditEventResponse.from(entry, auditLog.operatorNote(entry).orElse(null))));
  }

  /**
   * One audit entry.
   *
   * @param id the entry id
   * @param occurredAt when it happened
   * @param actorId who did it, absent when nobody was signed in
   * @param actorType whether a user of the restaurant, a platform operator or a paired device did
   *     it, absent when the platform did it by itself, such as a fee that starts on its date
   * @param action what happened
   * @param outcome whether it went through
   * @param targetType the kind of thing it was done to
   * @param targetId which one
   * @param clientIp the caller's address
   * @param userAgent the caller's browser or client
   * @param requestId the request id, for finding the request in the logs
   * @param deviceId the paired till or screen it was done on, absent for any other browser or app
   * @param operatorName the name of the Dishpatch operator who worked inside the restaurant, only
   *     on {@code OPERATOR_ACCESS_} actions
   * @param note why they came, or how they left, only on the same actions
   */
  public record AuditEventResponse(
      UUID id,
      Instant occurredAt,
      UUID actorId,
      @Schema(allowableValues = {"USER", "OPERATOR", "DEVICE"}) ActorType actorType,
      String action,
      AuditEvent.Outcome outcome,
      String targetType,
      String targetId,
      String clientIp,
      String userAgent,
      String requestId,
      @Schema(description = "The paired till or screen it was done on") UUID deviceId,
      @Schema(description = "The operator's name, on OPERATOR_ACCESS_ actions only")
          String operatorName,
      @Schema(description = "Why the operator came or how they left, on the same actions")
          String note) {

    /**
     * Copies an entry for the response.
     *
     * @param entry the stored entry
     * @param operator who the operator was and what they noted, or {@code null}
     * @return the response row
     */
    static AuditEventResponse from(AuditEntry entry, @Nullable OperatorNote operator) {
      // skipcq: JAVA-W1035 a record with fourteen fields, not a class of static members
      return new AuditEventResponse(
          entry.getId(),
          entry.getCreatedAt(),
          entry.getActorId().orElse(null),
          entry.getActorType() == ActorType.SYSTEM ? null : entry.getActorType(),
          entry.getAction(),
          entry.getOutcome(),
          entry.getTargetType().orElse(null),
          entry.getTargetId().orElse(null),
          entry.getClientIp().orElse(null),
          entry.getUserAgent().orElse(null),
          entry.getRequestId().orElse(null),
          entry.getDeviceId().orElse(null),
          operator == null ? null : operator.operatorName(),
          operator == null ? null : operator.note());
    }
  }
}
