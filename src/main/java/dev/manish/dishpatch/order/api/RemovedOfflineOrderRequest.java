package dev.manish.dishpatch.order.api;

import static dev.manish.dishpatch.order.domain.RemovedOfflineOrder.MAX_REFUSAL;
import static dev.manish.dishpatch.shared.validation.PlainText.ONE_LINE;

import dev.manish.dishpatch.order.domain.RemovedOfflineOrder;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * An order that a till took without a connection and gave up.
 *
 * @param number the number the till gave it
 * @param total what the till showed the guest
 * @param cashTaken the cash that went into the till for it
 * @param takenAt when the till took it
 * @param refusal why it was refused, as the till was told
 * @param removedBy who took it off the till's list
 * @param removedAt when
 */
@Schema(name = "RemovedOfflineOrderRequest")
record RemovedOfflineOrderRequest(
    @Schema(description = "The number the till gave it and told the guest", example = "FC-0042")
        @NotBlank @Size(max = 20) @Pattern(regexp = ONE_LINE) String number,
    @Schema(type = "string", example = "6.40")
        @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal total,
    @Schema(
            type = "string",
            example = "6.40",
            description = "The cash that the till kept for it; 0.00 for none")
        @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal cashTaken,
    @Schema(description = "When the till took it") @NotNull Instant takenAt,
    @Schema(description = "Why it was refused, such as the code of the last answer")
        @NotBlank @Size(max = MAX_REFUSAL) @Pattern(regexp = ONE_LINE) String refusal,
    @Schema(description = "The staff member who removed it, by their PIN") @NotNull UUID removedBy,
    @NotNull Instant removedAt) {

  RemovedOfflineOrder.Report report(UUID tillOrderId) {
    return new RemovedOfflineOrder.Report(
        tillOrderId, number, total, cashTaken, takenAt, refusal, removedBy, removedAt);
  }
}
