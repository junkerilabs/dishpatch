package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors of the platform's plans (KAN-162). */
public enum PlanErrorCode implements ErrorCode {

  /** Another plan already has the code. */
  PLAN_CODE_TAKEN(HttpStatus.CONFLICT, "Plan code already used"),

  /** A plan's terms are not allowed, such as a negative price. */
  INVALID_PLAN(HttpStatus.BAD_REQUEST, "Invalid plan");

  private final HttpStatus status;
  private final String title;

  PlanErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  @Override
  public HttpStatus status() {
    return status;
  }

  @Override
  public String title() {
    return title;
  }
}
