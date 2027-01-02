package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the identity module returns. */
public enum IdentityErrorCode implements ErrorCode {

  /** The new password is shorter than the minimum. */
  PASSWORD_TOO_SHORT(HttpStatus.BAD_REQUEST, "Password too short"),

  /** Another account of the restaurant, or another operator, already uses the email. */
  USER_ALREADY_EXISTS(HttpStatus.CONFLICT, "An account with this email exists"),

  /** An employee without an email was given one, but they already have one (KAN-495). */
  EMAIL_ALREADY_SET(HttpStatus.CONFLICT, "This person has an email"),

  /** Payroll knows somebody else of the restaurant by this number (KAN-512). */
  EMPLOYEE_NUMBER_TAKEN(HttpStatus.CONFLICT, "Somebody else has this number"),

  /** The change would leave the restaurant with no active owner. */
  LAST_OWNER(HttpStatus.CONFLICT, "The restaurant needs an owner"),

  /** Operators cannot be invited until this server knows the console page to link to (KAN-321). */
  OPERATOR_INVITATIONS_NOT_CONFIGURED(
      HttpStatus.SERVICE_UNAVAILABLE, "Operator invitations are not set up"),

  /** The person already chose a password, so there is no invitation to resend or revoke. */
  INVITATION_NOT_PENDING(HttpStatus.CONFLICT, "No pending invitation"),

  /** The caller may not give this role, or act on this user or on themselves. */
  ROLE_CHANGE_NOT_ALLOWED(HttpStatus.FORBIDDEN, "Role change not allowed"),

  /** Only to a manager can an owner allow to see what people earn (KAN-513). */
  PAY_ACCESS_FOR_MANAGERS(HttpStatus.CONFLICT, "This person is no manager"),

  /** The new password is longer than the hashing scheme can take. */
  PASSWORD_TOO_LONG(HttpStatus.BAD_REQUEST, "Password too long"),

  /** The new password is known from data breaches or common-password lists. */
  PASSWORD_COMPROMISED(HttpStatus.UNPROCESSABLE_CONTENT, "Password is known to be unsafe"),

  /** Sign-in refused, with no hint whether the email, the password or the account was at fault. */
  INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid email or password"),

  /** The refresh cookie is missing, unknown, expired, ended or was already used. */
  INVALID_REFRESH_TOKEN(HttpStatus.UNAUTHORIZED, "Session expired"),

  /**
   * An access token from before the account's access changed: a role, status or password change, or
   * signing out everywhere (KAN-249). The client refreshes or signs in again.
   */
  ACCESS_TOKEN_OUTDATED(HttpStatus.UNAUTHORIZED, "Session expired"),

  /** The device's credential is unknown, or someone unpaired it (KAN-362). Pair it again. */
  DEVICE_NOT_PAIRED(HttpStatus.UNAUTHORIZED, "Device not paired"),

  /** The code that pairs a device is unknown, used or too old (KAN-386). Make a new one. */
  INVALID_PAIRING_CODE(HttpStatus.UNPROCESSABLE_CONTENT, "Code expired or already used"),

  /** The location has as many devices paired as an operator allows it (KAN-362). */
  DEVICE_LIMIT_REACHED(HttpStatus.CONFLICT, "Device limit reached"),
  /** A location has one program of each kind that brings orders from outside (KAN-433). */
  PROGRAM_ALREADY_PAIRED(HttpStatus.CONFLICT, "Link already paired"),

  /** The new PIN is easy to guess, or another person's; the answer doesn't say which (KAN-363). */
  PIN_NOT_ACCEPTED(HttpStatus.UNPROCESSABLE_CONTENT, "Choose a different PIN"),

  /** Nobody who works at the till's location has this PIN. */
  WRONG_PIN(HttpStatus.UNPROCESSABLE_CONTENT, "Wrong PIN"),

  /** Too many wrong PINs on this device: a manager unlocks it from the admin. */
  PIN_ENTRY_LOCKED(HttpStatus.LOCKED, "PIN entry is locked"),

  /** The PIN was right, but its owner may not approve anything. */
  APPROVAL_NEEDS_MANAGER(HttpStatus.FORBIDDEN, "A manager must approve this"),

  /** The approval is unknown, used, too old, or for another action, order or person. */
  APPROVAL_NOT_VALID(HttpStatus.UNPROCESSABLE_CONTENT, "Approval no longer valid"),

  /** The password reset token is unknown, expired or already used. */
  INVALID_RESET_TOKEN(HttpStatus.UNPROCESSABLE_CONTENT, "Reset link expired or already used"),

  /** The email verification link is unknown, expired or already used (KAN-241). */
  INVALID_VERIFICATION_TOKEN(
      HttpStatus.UNPROCESSABLE_CONTENT, "Verification link expired or already used"),

  /**
   * A staff role was refused because the account's owner never confirmed the email address, so it
   * may belong to someone else (KAN-241). Invite the address instead.
   */
  STAFF_EMAIL_NOT_VERIFIED(HttpStatus.CONFLICT, "Email address not confirmed"),

  /** A password change named the wrong current password. */
  CURRENT_PASSWORD_INCORRECT(HttpStatus.UNPROCESSABLE_CONTENT, "Current password is incorrect"),

  /** The customer already saved the most delivery addresses they may (KAN-277). */
  ADDRESS_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Saved address limit reached"),

  /** An email change named the address the user already signs in with. */
  EMAIL_UNCHANGED(HttpStatus.UNPROCESSABLE_CONTENT, "Email is unchanged"),

  /** Someone with a staff role asked to delete their account; an owner removes their access. */
  STAFF_ACCOUNT_NOT_DELETABLE(HttpStatus.UNPROCESSABLE_CONTENT, "Staff account not deleted"),

  /** The customer deleted this account, so nobody can turn it on again. */
  ACCOUNT_DELETED(HttpStatus.CONFLICT, "Account was deleted"),

  /**
   * The email change link is unknown, expired or used, or the change can no longer be made, such as
   * when the new address was taken meanwhile.
   */
  INVALID_EMAIL_CHANGE_TOKEN(
      HttpStatus.UNPROCESSABLE_CONTENT, "Email change link expired or can no longer be used"),

  /** Only staff members and managers are given locations; owners act at every location. */
  NOT_LOCATION_STAFF(HttpStatus.UNPROCESSABLE_CONTENT, "User is not staff or a manager"),

  /** An authenticator code or recovery code is wrong or was used already (KAN-199, KAN-182). */
  INVALID_SECOND_FACTOR_CODE(HttpStatus.UNPROCESSABLE_CONTENT, "Code is incorrect"),

  /** The code that opens a restaurant's admin for an operator is unknown, used or too old. */
  INVALID_HANDOVER_CODE(HttpStatus.UNPROCESSABLE_CONTENT, "Code expired or already used"),

  /** Someone tried to set up an authenticator while one is already confirmed. */
  SECOND_FACTOR_ALREADY_SET_UP(HttpStatus.CONFLICT, "Authenticator already set up"),

  /** The step needs a confirmed authenticator, and there is none. */
  SECOND_FACTOR_NOT_SET_UP(HttpStatus.CONFLICT, "Authenticator not set up"),

  /**
   * The email and password are right, and the account also needs an authenticator code or a
   * recovery code (KAN-182). The client asks for it and sends the sign-in again with all three.
   */
  SECOND_FACTOR_REQUIRED(HttpStatus.FORBIDDEN, "Enter your authenticator code"),

  /** The restaurant requires an authenticator app, so its staff can't turn theirs off (KAN-182). */
  SECOND_FACTOR_REQUIRED_BY_RESTAURANT(
      HttpStatus.CONFLICT, "The restaurant requires an authenticator app"),

  /**
   * An operator tried an action on their own account that another operator must do: resetting their
   * authenticator or password, disabling or unlocking themselves.
   */
  OPERATOR_SELF_ACTION_NOT_ALLOWED(
      HttpStatus.FORBIDDEN, "Another operator must do this for your account"),

  /**
   * An operator's access to a restaurant ended: its hour is over, they left or signed out, or their
   * account or the restaurant changed (KAN-349). They start it again in the console.
   */
  OPERATOR_ACCESS_ENDED(HttpStatus.UNAUTHORIZED, "Access to the restaurant ended"),

  /** An operator restarted authenticator enrolment too often (KAN-246). */
  ENROLMENT_RESTART_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many enrolment restarts"),

  /** A browser called an endpoint that hands an app its refresh token (KAN-364). */
  APPS_ONLY(HttpStatus.FORBIDDEN, "Not for browsers"),

  /** This installation has no page for approving outside programs (KAN-372). */
  PROGRAM_ACCESS_NOT_AVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE, "Outside programs can't be connected here"),

  /** The restaurant doesn't let outside programs in; an owner can turn it on (KAN-372). */
  PROGRAM_ACCESS_OFF(HttpStatus.CONFLICT, "Outside programs are turned off"),

  /** What an outside program asks for can't be approved as it stands (KAN-372). */
  INVALID_PROGRAM_REQUEST(HttpStatus.UNPROCESSABLE_CONTENT, "Program's request not accepted"),

  /** The website the request came from is not set up for passkeys (KAN-190). */
  PASSKEYS_NOT_AVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Passkeys are not available here"),

  /** A passkey, or the attempt to add or use one, was not accepted (KAN-190). */
  PASSKEY_REFUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Passkey not accepted"),

  /** The person already has the most passkeys they may (KAN-190). */
  PASSKEY_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_CONTENT, "Passkey limit reached"),

  /** Too many invitation emails for this restaurant or this invitation (KAN-252). */
  INVITATION_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many invitation emails");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  IdentityErrorCode(HttpStatus status, String title) {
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
