package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.OutsideProgram;
import dev.manish.dishpatch.identity.domain.ProgramConnection;
import dev.manish.dishpatch.identity.domain.ProgramScope;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.SessionsEnded;
import dev.manish.dishpatch.identity.domain.StaffSignInSettings;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OutsideProgramRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramConnectionRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows;
import dev.manish.dishpatch.identity.infrastructure.StaffSignInSettingsRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lets an owner or manager allow an outside program limited access to their restaurant, and take it
 * back (KAN-372). The program never sees their password: they sign in here as they always do, read
 * what it asks for, and it gets tokens of its own.
 */
public class ProgramAccess {

  /** What audit events here are about. */
  static final String TARGET_TYPE = "program";

  /** Audit action when someone lets a program in. */
  static final String CONNECTED = "PROGRAM_CONNECTED";

  /** Audit action when someone takes a program's access back. */
  static final String DISCONNECTED = "PROGRAM_DISCONNECTED";

  /** Audit action when an owner lets the restaurant's people connect programs. */
  static final String TURNED_ON = "PROGRAM_ACCESS_TURNED_ON";

  /** Audit action when an owner stops that, which ends every connection. */
  static final String TURNED_OFF = "PROGRAM_ACCESS_TURNED_OFF";

  private static final Sort NEWEST_FIRST =
      Sort.by(Sort.Order.desc("approvedAt"), Sort.Order.desc("id"));

  private final ProgramAccessProperties properties;
  private final ProgramRequests requests;
  private final ProgramConnectionRepository connections;
  private final ProgramSessionRows sessions;
  private final OutsideProgramRepository programs;
  private final StaffSignInSettingsRepository settings;
  private final UserRepository users;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param properties whether this installation has the feature
   * @param requests checks what programs ask for
   * @param connections the connection table
   * @param sessions the session table
   * @param programs the program table
   * @param settings where the restaurant's switch is kept
   * @param users the user table
   * @param events where audit events are published
   * @param clock the time things are approved
   */
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  public ProgramAccess(
      ProgramAccessProperties properties,
      ProgramRequests requests,
      ProgramConnectionRepository connections,
      ProgramSessionRows sessions,
      OutsideProgramRepository programs,
      StaffSignInSettingsRepository settings,
      UserRepository users,
      ApplicationEventPublisher events,
      Clock clock) {
    this.properties = properties;
    this.requests = requests;
    this.connections = connections;
    this.sessions = sessions;
    this.programs = programs;
    this.settings = settings;
    this.users = users;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Whether this installation can connect programs, and whether the restaurant lets its people.
   *
   * @return both
   */
  @Transactional(readOnly = true)
  public Switch current() {
    return new Switch(
        properties.isAvailable(),
        settings.findForCurrentTenant().map(StaffSignInSettings::isProgramsAllowed).orElse(false));
  }

  /**
   * Lets the restaurant's owners and managers connect programs, or stops it. Stopping ends every
   * connection, so turning it on again brings none back.
   *
   * @param allowed whether they may
   * @throws DomainException with {@link IdentityErrorCode#PROGRAM_ACCESS_NOT_AVAILABLE} when this
   *     installation has no approval page
   */
  @Transactional
  public void allow(boolean allowed) {
    if (allowed) {
      requireAvailable();
    }
    StaffSignInSettings current =
        settings.findForCurrentTenant().orElseGet(StaffSignInSettings::new);
    if (current.isProgramsAllowed() == allowed) {
      return;
    }
    current.allowPrograms(allowed);
    settings.saveAndFlush(current);
    if (!allowed) {
      connections.deleteEveryConnection();
    }
    events.publishEvent(
        new AuditEvent(
            allowed ? TURNED_ON : TURNED_OFF,
            AuditEvent.Outcome.SUCCESS,
            null,
            "sign_in_settings",
            null));
  }

  /**
   * What a program asks for, for the person to read before they approve it.
   *
   * @param query the approval page's own query
   * @return who asks for what
   */
  @Transactional(readOnly = true)
  public Review review(String query) {
    requireAllowed();
    ProgramRequests.Request request = requests.read(query);
    return new Review(
        request.program(), URI.create(request.code().redirectUri()).getHost(), request.scopes());
  }

  /**
   * Lets a program in as it asked.
   *
   * @param query the approval page's own query
   * @param userId the signed-in owner or manager
   * @param tokenVersion the version their access token names
   * @return where to send the person, with the code the program exchanges for its tokens
   */
  @Transactional
  public String approve(String query, UUID userId, long tokenVersion) {
    requireAvailable();
    ProgramRequests.Request request = requests.read(query);
    if (!sessions.lockAllowed()) {
      throw off();
    }
    // Waits for a change of the person that is under way, such as a new password, and holds the
    // next one off until the end. A token from before that change must not outlive it here.
    users.lockById(userId);
    User person =
        users
            .findWithRolesById(userId)
            .filter(found -> mayLetIn(found) && found.getTokenVersion() == tokenVersion)
            .orElseThrow(() ->
                new DomainException(
                    IdentityErrorCode.ACCESS_TOKEN_OUTDATED,
                    "Your access changed. Sign in again."));
    Instant now = clock.instant();
    OutsideProgram program = request.program();
    program.used(now);
    programs.saveAndFlush(program);
    ProgramConnection connection =
        connections
            .findByPersonAndProgram(person, program)
            .orElseGet(() -> new ProgramConnection(person, program));
    connection.approve(request.scopes(), now);
    UUID connectionId = connections.saveAndFlush(connection).getId();
    ProgramToken session = ProgramToken.ofSession(TenantContext.require(), UUID.randomUUID());
    String code = session.newCode();
    sessions.insert(
        session.sessionId(),
        connectionId,
        request.code(),
        OpaqueTokens.hash(code),
        now.plus(ProgramAccessProperties.CODE_TIME_TO_LIVE));
    audit(CONNECTED, program);
    return requests.answer(request, OAuth2ParameterNames.CODE, code);
  }

  /**
   * Turns a program away.
   *
   * @param query the approval page's own query
   * @return where to send the person, so the program knows
   */
  @Transactional(readOnly = true)
  public String refuse(String query) {
    requireAllowed();
    return requests.answer(
        requests.read(query), OAuth2ParameterNames.ERROR, OAuth2ErrorCodes.ACCESS_DENIED);
  }

  /**
   * Pages the restaurant's connections, last approved first.
   *
   * @param userId only this person's, or null for everyone's
   * @param pageable the page; any sort is ignored
   * @return one page of connections
   */
  @Transactional(readOnly = true)
  public Page<ProgramConnection> connected(@Nullable UUID userId, Pageable pageable) {
    return connections.findPage(
        userId, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST));
  }

  /**
   * Takes a program's access back. It gets no new token from this moment, and the last one it holds
   * works for at most a quarter of an hour.
   *
   * @param connectionId the connection
   * @param userId only when it is this person's, or null for anyone's
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is no such one
   */
  @Transactional
  public void disconnect(UUID connectionId, @Nullable UUID userId) {
    ProgramConnection connection =
        connections
            .findById(connectionId)
            .filter(found -> userId == null || found.getPerson().getId().equals(userId))
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such connection"));
    OutsideProgram program = connection.getProgram();
    if (connections.deleteConnection(connectionId) == 1) {
      audit(DISCONNECTED, program);
    }
  }

  /**
   * Ends every connection of a person whose sessions all ended: their password, second step, roles
   * or status changed, or they signed out everywhere.
   *
   * @param event whose sessions
   */
  @EventListener
  @Transactional
  public void onSessionsEnded(SessionsEnded event) {
    connections.deleteAllOf(event.userId());
  }

  private static boolean mayLetIn(User person) {
    return person.getStatus() == UserStatus.ACTIVE
        && person.getRoles().stream().anyMatch(role -> role.covers(Role.MANAGER));
  }

  private void requireAvailable() {
    if (!properties.isAvailable()) {
      throw new DomainException(
          IdentityErrorCode.PROGRAM_ACCESS_NOT_AVAILABLE,
          "This installation has no page for approving outside programs.");
    }
  }

  private void requireAllowed() {
    requireAvailable();
    if (!current().allowed()) {
      throw off();
    }
  }

  private static DomainException off() {
    return new DomainException(
        IdentityErrorCode.PROGRAM_ACCESS_OFF,
        "An owner has to turn on outside programs for this restaurant first.");
  }

  private void audit(String action, OutsideProgram program) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, null, TARGET_TYPE, program.getId().toString())
            .withDetail(program.getName()));
  }

  /**
   * The restaurant's switch.
   *
   * @param available whether this installation can connect programs at all
   * @param allowed whether the restaurant's owners and managers may
   */
  public record Switch(boolean available, boolean allowed) {}

  /**
   * What a person approves.
   *
   * @param program who asks
   * @param returnsTo the website the person goes back to, the one thing about the program that is
   *     certain
   * @param scopes what it asks to do
   */
  public record Review(OutsideProgram program, String returnsTo, List<ProgramScope> scopes) {}
}
