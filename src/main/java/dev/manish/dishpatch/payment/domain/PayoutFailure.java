package dev.manish.dishpatch.payment.domain;

/** Why a bank refused a payout, in words an owner can act on (KAN-319). */
public final class PayoutFailure {

  private PayoutFailure() {}

  /**
   * Explains the provider's failure code.
   *
   * @param code such as {@code account_closed}
   * @return what happened and what to do about it
   */
  public static String explain(String code) {
    return switch (code) {
      case "account_closed" ->
          "The bank account is closed. Add another bank account in your Stripe Dashboard.";
      case "account_frozen", "bank_account_restricted" ->
          "The bank account is frozen or does not take this kind of deposit. Ask your bank, or add"
              + " another bank account in your Stripe Dashboard.";
      case "bank_ownership_changed" ->
          "The bank changed owner and the account number no longer works. Add the new bank details"
              + " in your Stripe Dashboard.";
      case "invalid_account_number", "no_account" ->
          "The bank could not find the account. Check the account and routing numbers in your"
              + " Stripe Dashboard.";
      case "incorrect_account_holder_name",
          "incorrect_account_holder_address",
          "incorrect_account_holder_tax_id" ->
          "The account holder's details do not match the bank's records. Correct them in your"
              + " Stripe Dashboard.";
      case "invalid_currency", "unsupported_card" ->
          "The bank account or card cannot receive this payout. Add another one in your Stripe"
              + " Dashboard.";
      default ->
          "The bank did not accept the payout. Ask your bank why, or check the bank details in your"
              + " Stripe Dashboard.";
    };
  }
}
