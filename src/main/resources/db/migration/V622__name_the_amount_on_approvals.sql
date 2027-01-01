-- KAN-376: how much money a manager's approval is for: what a discount takes off, the cash that
-- leaves the drawer or the cash counted in it. Empty when the action has no amount, such as
-- cancelling an order. Its currency is the location's.
ALTER TABLE staff_approvals ADD COLUMN amount numeric(12, 2);
-- Every existing row passes the new checks, so nothing is checked now.
ALTER TABLE staff_approvals
    ADD CONSTRAINT ck_staff_approvals_amount CHECK (amount >= 0) NOT VALID;

-- Closing the drawer is approved apart from taking cash out of it.
ALTER TABLE staff_approvals DROP CONSTRAINT ck_staff_approvals_action;
ALTER TABLE staff_approvals ADD CONSTRAINT ck_staff_approvals_action CHECK (
    action IN ('CANCEL_ORDER', 'DISCOUNT', 'CASH_DRAWER', 'CLOSE_DRAWER')) NOT VALID;
