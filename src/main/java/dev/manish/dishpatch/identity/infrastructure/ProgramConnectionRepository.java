package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OutsideProgram;
import dev.manish.dishpatch.identity.domain.ProgramConnection;
import dev.manish.dishpatch.identity.domain.User;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and writes the current tenant's connections to outside programs (KAN-372). */
public interface ProgramConnectionRepository extends Repository<ProgramConnection, UUID> {

  /**
   * Saves a connection and writes it now, so a session can point at it.
   *
   * @param connection the connection
   * @return the saved connection
   */
  ProgramConnection saveAndFlush(ProgramConnection connection);

  /**
   * A person's connection to a program.
   *
   * @param person the person
   * @param program the program
   * @return the connection, or empty when there is none
   */
  Optional<ProgramConnection> findByPersonAndProgram(User person, OutsideProgram program);

  /**
   * A connection, with whose it is and the program.
   *
   * @param id the connection
   * @return the connection, or empty when there is none
   */
  @EntityGraph(attributePaths = {"person", "program"})
  Optional<ProgramConnection> findById(UUID id);

  /**
   * Pages the restaurant's connections, with whose each is and the program.
   *
   * @param userId only this person's, or null for everyone's
   * @param pageable the page and sort
   * @return one page of connections
   */
  @EntityGraph(attributePaths = {"person", "program"})
  @Query("select c from ProgramConnection c where :userId is null or c.person.id = :userId")
  Page<ProgramConnection> findPage(@Param("userId") UUID userId, Pageable pageable);

  /**
   * Deletes a connection with its sessions, if it is still there.
   *
   * @param id the connection
   * @return how many were deleted, 0 or 1
   */
  @Modifying(flushAutomatically = true)
  @Query("delete from ProgramConnection c where c.id = :id")
  int deleteConnection(@Param("id") UUID id);

  /**
   * Deletes a person's connections with their sessions.
   *
   * @param userId the person
   * @return how many were deleted
   */
  @Modifying(flushAutomatically = true)
  @Query("delete from ProgramConnection c where c.person.id = :userId")
  int deleteAllOf(@Param("userId") UUID userId);

  /**
   * Deletes every connection of the restaurant with their sessions.
   *
   * @return how many were deleted
   */
  @Modifying(flushAutomatically = true)
  @Query("delete from ProgramConnection c")
  int deleteEveryConnection();
}
