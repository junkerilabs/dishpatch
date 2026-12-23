-- KAN-244: a refresh token says whether its session passed the authenticator app step. Rows
-- written by code from before that step (an older instance during a rolling deploy, or after a
-- rollback) leave the column out and get false, so refreshing them never gives a token that
-- claims both steps.
ALTER TABLE operator_refresh_tokens
    ADD COLUMN second_step_passed boolean NOT NULL DEFAULT false;

-- Every session left now was started before this column existed, so none of them can show it
-- passed the second step. Operators sign in again.
DELETE FROM operator_refresh_tokens;
