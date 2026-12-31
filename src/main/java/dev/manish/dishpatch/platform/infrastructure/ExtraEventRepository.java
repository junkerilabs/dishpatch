package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.Extra;
import dev.manish.dishpatch.platform.domain.ExtraEvent;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The history of the bound tenant's extras (KAN-412). */
public interface ExtraEventRepository extends Repository<ExtraEvent, UUID> {

  /**
   * Keeps a change.
   *
   * @param event the change
   * @return the saved row
   */
  ExtraEvent save(ExtraEvent event);

  /**
   * The latest changes of an extra.
   *
   * @param extra the extra
   * @param locationId the location, or {@code null} for the whole restaurant
   * @return up to 20 changes, newest first
   */
  @BoundedResult("the latest 20 changes of one extra")
  List<ExtraEvent> findFirst20ByExtraAndLocationIdOrderByCreatedAtDescIdDesc(
      Extra extra, UUID locationId);
}
