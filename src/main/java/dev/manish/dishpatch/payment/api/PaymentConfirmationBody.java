package dev.manish.dishpatch.payment.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * The card the customer entered, for the server to confirm the payment with (KAN-238).
 *
 * @param confirmationToken the confirmation token Stripe.js made from the customer's card or wallet
 */
public record PaymentConfirmationBody(
    @Schema(
            description =
                "The confirmation token from stripe.createConfirmationToken, such as ctoken_123")
        @NotBlank @Pattern(regexp = "^ctoken_[A-Za-z0-9_]{1,200}$") String confirmationToken) {}
