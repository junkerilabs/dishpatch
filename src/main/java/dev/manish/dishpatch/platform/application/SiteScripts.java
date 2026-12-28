package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.platform.domain.SiteDesign;
import dev.manish.dishpatch.platform.domain.SiteDesign.Change;
import dev.manish.dishpatch.platform.domain.SiteDesignErrorCode;
import dev.manish.dishpatch.platform.domain.SiteScript;
import dev.manish.dishpatch.platform.domain.SiteScriptRevision;
import dev.manish.dishpatch.platform.infrastructure.SiteScriptRevisionRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The custom scripts on the bound tenant's website (KAN-346). A platform operator's save is live at
 * once. Each saved version is kept, code included, and the activity log points at it.
 */
@Service
public class SiteScripts {

  private static final String SCRIPT = "site_script";
  private static final String REVISION = "site_script_revision";
  private static final String LOADS_FROM = "[src]";

  private final SiteDesigns designs;
  private final SiteScriptRevisionRepository revisions;
  private final AccountNames names;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param designs the design the scripts belong to
   * @param revisions keeps every saved version
   * @param names the names of the operators who changed a script
   * @param events publishes audit events
   * @param clock when a change is made
   */
  public SiteScripts(
      SiteDesigns designs,
      SiteScriptRevisionRepository revisions,
      AccountNames names,
      ApplicationEventPublisher events,
      Clock clock) {
    this.designs = designs;
    this.revisions = revisions;
    this.names = names;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The scripts, on or off.
   *
   * @return the scripts and the design's version
   */
  @Transactional(readOnly = true)
  public ScriptsView view() {
    return viewOf(designs.current());
  }

  /**
   * The scripts as saved, on or off, without who changed them.
   *
   * @return the scripts, oldest first
   */
  @Transactional(readOnly = true)
  public List<SiteScript> all() {
    return designs.current().getScripts();
  }

  /**
   * What the storefront loads on a page.
   *
   * @param page the page
   * @return the scripts that are on and may load there, oldest first
   */
  @Transactional(readOnly = true)
  public List<SiteScript> on(SiteScript.Page page) {
    return all().stream()
        .filter(SiteScript::enabled)
        .filter(script -> script.pages().contains(page))
        .toList();
  }

  /**
   * What the storefront runs for a placed order.
   *
   * @return the scripts that are on and have code for it, oldest first
   */
  @Transactional(readOnly = true)
  public List<SiteScript> forPlacedOrders() {
    return all().stream()
        .filter(SiteScript::enabled)
        .filter(script -> script.orderCode() != null)
        .toList();
  }

  /**
   * Adds a script.
   *
   * @param precondition the design's version the caller read
   * @param input the script
   * @param operatorId the operator who adds it
   * @return the scripts after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, or {@code SITE_SCRIPTS_FULL} when there are too many
   */
  @Transactional
  public ScriptsView add(IfMatch precondition, ScriptInput input, UUID operatorId) {
    Change change = by(operatorId);
    SiteScript script = scriptOf(UUID.randomUUID(), input, change);
    SiteDesign saved = designs.change(precondition, design -> design.addScript(script, change));
    record(
        "SITE_SCRIPT_ADDED",
        script,
        input.reason(),
        new ChangeSummary()
            .note("Placement: %s".formatted(script.placement()))
            .note("Pages: %s".formatted(script.pages()))
            .note(script.enabled() ? "On" : "Off"));
    return viewOf(saved);
  }

  /**
   * Changes a script, or switches it on.
   *
   * @param precondition the design's version the caller read
   * @param scriptId the script
   * @param input the whole script as it should be
   * @param operatorId the operator who changes it
   * @return the scripts after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, or {@code SITE_SCRIPT_NOT_FOUND}
   */
  @Transactional
  public ScriptsView change(
      IfMatch precondition, UUID scriptId, ScriptInput input, UUID operatorId) {
    SiteScript before = designs.current().getScript(scriptId);
    Change change = by(operatorId);
    SiteScript after = scriptOf(scriptId, input, change);
    ChangeSummary summary =
        new ChangeSummary()
            .add("Name", before.name(), after.name())
            .add("Purpose", before.purpose(), after.purpose())
            .add("Placement", before.placement(), after.placement())
            .add("Pages", before.pages(), after.pages())
            .add("On", before.enabled(), after.enabled());
    if (!before.code().equals(after.code())) {
      summary.note("Code changed");
    }
    if (!Objects.equals(before.orderCode(), after.orderCode())) {
      summary.note("Order code changed");
    }
    SiteDesign saved = designs.change(precondition, design -> design.changeScript(after, change));
    record("SITE_SCRIPT_CHANGED", after, input.reason(), summary);
    return viewOf(saved);
  }

  /**
   * Switches a script off.
   *
   * @param precondition the design's version the caller read
   * @param scriptId the script
   * @param operatorId the operator who switches it off
   * @return the scripts after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, or {@code SITE_SCRIPT_NOT_FOUND}
   */
  @Transactional
  public ScriptsView switchOff(IfMatch precondition, UUID scriptId, UUID operatorId) {
    SiteDesign saved =
        designs.change(precondition, design -> design.switchScriptOff(scriptId, by(operatorId)));
    events.publishEvent(
        event("SITE_SCRIPT_SWITCHED_OFF", SCRIPT, scriptId)
            .withDetail("Script: %s".formatted(saved.getScript(scriptId).name())));
    return viewOf(saved);
  }

  /**
   * Removes a script. Its saved versions stay.
   *
   * @param precondition the design's version the caller read
   * @param scriptId the script
   * @param operatorId the operator who removes it
   * @return the scripts after the change
   * @throws DomainException with {@code PRECONDITION_FAILED} or {@code STALE_VERSION} when the
   *     design changed since it was read, or {@code SITE_SCRIPT_NOT_FOUND}
   */
  @Transactional
  public ScriptsView remove(IfMatch precondition, UUID scriptId, UUID operatorId) {
    SiteScript removed = designs.current().getScript(scriptId);
    SiteDesign saved =
        designs.change(precondition, design -> design.removeScript(scriptId, by(operatorId)));
    events.publishEvent(
        event("SITE_SCRIPT_REMOVED", SCRIPT, scriptId)
            .withDetail("Script: %s".formatted(removed.name())));
    return viewOf(saved);
  }

  /**
   * A script as it was saved once, which an activity entry points at.
   *
   * @param revisionId the saved version
   * @return the script then, and why it was saved
   * @throws DomainException with {@code SITE_SCRIPT_NOT_FOUND} when the tenant has no such one
   */
  @Transactional(readOnly = true)
  public RevisionView revision(UUID revisionId) {
    return revisions
        .findById(revisionId)
        .map(kept -> new RevisionView(viewOf(kept.getScript()), kept.getReason()))
        .orElseThrow(() ->
            new DomainException(
                SiteDesignErrorCode.SITE_SCRIPT_NOT_FOUND,
                "This restaurant's website has no such saved script."));
  }

  private void record(String action, SiteScript script, String reason, ChangeSummary summary) {
    SiteScriptRevision kept = revisions.save(new SiteScriptRevision(script, reason));
    events.publishEvent(
        event(action, REVISION, kept.getId())
            .withDetail(
                "Script: %s; Reason: %s; %s".formatted(script.name(), reason, summary.text())));
  }

  private Change by(UUID operatorId) {
    return new Change(clock.instant(), operatorId, true);
  }

  private static SiteScript scriptOf(UUID id, ScriptInput input, Change change) {
    List<String> sources =
        Stream.of(
                WebOrigins.of(input.code(), LOADS_FROM),
                WebOrigins.of(input.orderCode().orElse(""), LOADS_FROM),
                input.extraSources())
            .flatMap(List::stream)
            .distinct()
            .sorted()
            .toList();
    return new SiteScript(
        id,
        input.name(),
        input.purpose(),
        input.code(),
        input.orderCode().orElse(null),
        input.placement(),
        input.pages().stream().distinct().sorted().toList(),
        input.extraSources(),
        sources,
        input.enabled(),
        change.at(),
        change.by());
  }

  private static AuditEvent event(String action, String target, UUID targetId) {
    return new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, target, targetId.toString());
  }

  private ScriptsView viewOf(SiteDesign design) {
    return new ScriptsView(
        design.getScripts().stream().map(this::viewOf).toList(), SiteDesigns.versionOf(design));
  }

  private ScriptView viewOf(SiteScript script) {
    return new ScriptView(script, names.ofOperator(script.changedBy()));
  }

  /**
   * A script as an operator types it.
   *
   * @param name what operators and the owner know it by
   * @param purpose what it is for
   * @param code the HTML its provider gives
   * @param orderCode the code for a placed order, if any
   * @param placement where in the page it loads
   * @param pages the pages it loads on
   * @param extraSources the addresses it uses that its code does not show
   * @param enabled whether it is on
   * @param reason why the operator saves it
   */
  public record ScriptInput(
      String name,
      String purpose,
      String code,
      Optional<String> orderCode,
      SiteScript.Placement placement,
      List<SiteScript.Page> pages,
      List<String> extraSources,
      boolean enabled,
      String reason) {}

  /**
   * A website's scripts as operators see them.
   *
   * @param scripts the scripts, oldest first
   * @param version the design's version, which a change must name
   */
  public record ScriptsView(List<ScriptView> scripts, long version) {}

  /**
   * One script as operators see it.
   *
   * @param script the script
   * @param changedByName who saved it last, while their account exists
   */
  public record ScriptView(SiteScript script, Optional<String> changedByName) {}

  /**
   * A script as it was saved once.
   *
   * @param saved the script then
   * @param reason why it was saved
   */
  public record RevisionView(ScriptView saved, String reason) {}
}
