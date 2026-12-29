package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OutsideProgram;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves programs from outside (KAN-372). They belong to no tenant. */
public interface OutsideProgramRepository extends Repository<OutsideProgram, UUID> {

  /**
   * Saves a program and writes it now.
   *
   * @param program the program
   * @return the saved program
   */
  OutsideProgram saveAndFlush(OutsideProgram program);

  /**
   * The program with a row id.
   *
   * @param id the row's id
   * @return the program, or empty when there is none
   */
  Optional<OutsideProgram> findById(UUID id);

  /**
   * The program with a client id.
   *
   * @param clientId the id it got when it registered
   * @return the program, or empty when it never registered or was removed
   */
  Optional<OutsideProgram> findByClientId(String clientId);
}
