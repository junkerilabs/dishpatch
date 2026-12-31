package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the printing module returns. */
public enum PrintingErrorCode implements ErrorCode {

  /** The document is larger than one printer frame can carry. */
  PRINT_JOB_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "Print job too large"),

  /** This restaurant has already added a printer with this CPU id. */
  PRINTER_ALREADY_ADDED(HttpStatus.CONFLICT, "Printer already added"),

  /** The printer has not been claimed with the code it printed yet (KAN-269). */
  PRINTER_NOT_CLAIMED(HttpStatus.CONFLICT, "Printer not claimed"),

  /** None of the location's printers prints this kind of document (KAN-290). */
  NO_PRINTER_FOR_DOCUMENT(HttpStatus.CONFLICT, "No printer for this document"),

  /** A printer can't print for these kitchen stations (KAN-389). */
  PRINTER_STATIONS_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Printer stations not usable"),

  /** A restaurant's own broker failed its connection test or may not be used (KAN-210). */
  PRINTER_BROKER_REFUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Printer broker not usable"),

  /** The broker changed, so its password has to be entered again (KAN-210). */
  PRINTER_BROKER_PASSWORD_REQUIRED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Printer broker password required"),

  /** The printer has already been claimed, so it prints no new code. */
  PRINTER_ALREADY_CLAIMED(HttpStatus.CONFLICT, "Printer already claimed"),

  /**
   * The code is not the printer's current one: wrong, expired, used up, or the printer can't be
   * claimed. All of these look the same, so a failed claim says nothing about another restaurant.
   */
  PRINTER_CLAIM_CODE_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "Printer code not accepted"),

  /** Printing is turned off on this server, so no printer can get a broker login. */
  PRINTING_OFF(HttpStatus.CONFLICT, "Printing is turned off"),

  /**
   * The location prints through the restaurant's own broker (KAN-210), whose printer accounts the
   * restaurant makes itself, so the platform gives it none (KAN-293).
   */
  PRINTER_USES_OWN_BROKER(HttpStatus.CONFLICT, "Printer uses the restaurant's own broker");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  PrintingErrorCode(HttpStatus status, String title) {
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
