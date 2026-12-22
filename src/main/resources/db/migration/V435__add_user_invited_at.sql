-- Staff invitations (KAN-157): set when a person is invited, and cleared once they choose their
-- password, so operators and admins can list, resend and revoke invitations still pending.
ALTER TABLE users ADD COLUMN invited_at timestamptz;
-- No backfill: no environment holds data yet, and an older row has no marker that tells a
-- pending invitation from an account whose owner already chose a password.
