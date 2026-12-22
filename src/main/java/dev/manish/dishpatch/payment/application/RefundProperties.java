package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Who may give money back (KAN-117).
 *
 * @param ownerApprovalAbove refunds above this amount, in the order's currency, need an owner;
 *     unset lets managers refund any amount at their own locations. A per-restaurant setting can
 *     replace it later.
 */
@Validated
@ConfigurationProperties("dishpatch.refunds")
public record RefundProperties(@PositiveOrZero BigDecimal ownerApprovalAbove) {}
