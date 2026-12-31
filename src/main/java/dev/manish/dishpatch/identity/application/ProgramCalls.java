package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.ProgramCall;
import dev.manish.dishpatch.identity.domain.ProgramConnection;
import dev.manish.dishpatch.identity.infrastructure.ProgramCallRepository;
import dev.manish.dishpatch.identity.infrastructure.ProgramConnectionRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.mcp.ToolCallLog;
import dev.manish.dishpatch.shared.security.ConnectedProgram;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What outside programs asked for in people's names, kept for 90 days (KAN-399). */
@Service
public class ProgramCalls implements ToolCallLog {

  /** Newest first, with the id breaking ties between calls made in the same instant. */
  private static final Sort NEWEST_FIRST =
      Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

  private static final Instant LATEST = Instant.parse("9999-01-01T00:00:00Z");

  private final ProgramCallRepository calls;
  private final ProgramConnectionRepository connections;

  /**
   * Creates the service.
   *
   * @param calls the table of calls
   * @param connections says who let a program in
   */
  ProgramCalls(ProgramCallRepository calls, ProgramConnectionRepository connections) {
    this.calls = calls;
    this.connections = connections;
  }

  @Override
  @Transactional
  public void keep(ConnectedProgram by, ToolCall call) {
    ProgramConnection connection =
        connections
            .findById(by.connectionId())
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such connection"));
    calls.save(new ProgramCall(connection, call));
  }

  /**
   * Pages the calls, newest first.
   *
   * @param filter which calls
   * @param pageable the page; any sort is ignored
   * @return one page of calls
   */
  @Transactional(readOnly = true)
  public Page<ProgramCall> search(Filter filter, Pageable pageable) {
    return calls.search(
        filter.userId(),
        filter.connectionId(),
        Objects.requireNonNullElse(filter.from(), Instant.EPOCH),
        Objects.requireNonNullElse(filter.to(), LATEST),
        PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), NEWEST_FIRST));
  }

  /**
   * Which calls to include. Every part is optional.
   *
   * @param userId only calls for this person, or null for everyone
   * @param connectionId only this connection's, or null for all
   * @param from only calls at or after this time, or null
   * @param to only calls before this time, or null
   */
  public record Filter(
      @Nullable UUID userId,
      @Nullable UUID connectionId,
      @Nullable Instant from,
      @Nullable Instant to) {}
}
