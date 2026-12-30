package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.ProgramCall;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Writes and reads what outside programs asked for in the current tenant (KAN-399). */
public interface ProgramCallRepository extends Repository<ProgramCall, UUID> {

  /**
   * Keeps a call.
   *
   * @param call the new call
   * @return the saved call
   */
  ProgramCall save(ProgramCall call);

  /**
   * Pages the calls, with for whom each was made.
   *
   * @param userId only this person's, or null for everyone's
   * @param connectionId only this connection's, or null for all
   * @param from only calls at or after this time
   * @param to only calls before this time
   * @param pageable the page and sort
   * @return one page of calls
   */
  @EntityGraph(attributePaths = "person")
  @Query(
      """
      select c from ProgramCall c
       where (:userId is null or c.person.id = :userId)
         and (:connectionId is null or c.connectionId = :connectionId)
         and c.createdAt >= :from and c.createdAt < :to
      """)
  Page<ProgramCall> search(
      @Param("userId") @Nullable UUID userId,
      @Param("connectionId") @Nullable UUID connectionId,
      @Param("from") Instant from,
      @Param("to") Instant to,
      Pageable pageable);
}
