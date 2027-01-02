package dev.manish.dishpatch.marketing.api;

import dev.manish.dishpatch.marketing.application.AutomaticEmails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What guests get for their birthday (KAN-517), so that the website can ask when it is. */
@RestController
@PermitAll
public class BirthdayTreatController {

  private final AutomaticEmails emails;

  /**
   * Creates the controller.
   *
   * @param emails knows the birthday email
   */
  public BirthdayTreatController(AutomaticEmails emails) {
    this.emails = emails;
  }

  /**
   * The treat.
   *
   * @return what it is, without anything while the restaurant gives none
   */
  @GetMapping("/api/v1/offer-emails/birthday-treat")
  @Operation(
      operationId = "getBirthdayTreat",
      summary = "Read what guests who want offers get by email for their birthday")
  @ApiResponse(responseCode = "200", description = "OK")
  public BirthdayTreatResponse getBirthdayTreat() {
    return new BirthdayTreatResponse(emails.birthdayTreat().orElse(null));
  }

  /**
   * The birthday treat.
   *
   * @param treat what it is; absent while the restaurant gives none
   */
  public record BirthdayTreatResponse(@Schema(example = "A free Gulab Jamun") String treat) {}
}
