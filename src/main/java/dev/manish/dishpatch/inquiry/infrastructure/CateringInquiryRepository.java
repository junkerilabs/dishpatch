package dev.manish.dishpatch.inquiry.infrastructure;

import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.inquiry.domain.CateringInquiry;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** Saves and finds catering inquiries, in the bound tenant. */
public interface CateringInquiryRepository extends Repository<CateringInquiry, UUID> {

  /**
   * Saves an inquiry.
   *
   * @param inquiry the inquiry
   * @return the saved row
   */
  CateringInquiry save(CateringInquiry inquiry);

  /** Writes pending changes now, so a changed row's new version can be read. */
  void flush();

  /**
   * Finds an inquiry.
   *
   * @param id the inquiry
   * @return the inquiry, or empty when the tenant has none with that id
   */
  Optional<CateringInquiry> findById(UUID id);

  /**
   * Finds a location's inquiry.
   *
   * @param id the inquiry
   * @param locationId the location
   * @return the inquiry, or empty when the location has none with that id
   */
  Optional<CateringInquiry> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * Pages a location's inquiries.
   *
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of inquiries
   */
  Page<CateringInquiry> findByLocationId(UUID locationId, Pageable pageable);

  /**
   * Pages a location's inquiries with one status.
   *
   * @param locationId the location
   * @param status the status
   * @param pageable the page and sort
   * @return one page of inquiries
   */
  Page<CateringInquiry> findByLocationIdAndStatus(
      UUID locationId, InquiryStatus status, Pageable pageable);
}
