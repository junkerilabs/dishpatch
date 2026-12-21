-- Staff invitations (KAN-157): set when a person is invited, and cleared once they choose their
-- password, so operators and admins can list, resend and revoke invitations still pending.
ALTER TABLE users ADD COLUMN invited_at timestamptz;
