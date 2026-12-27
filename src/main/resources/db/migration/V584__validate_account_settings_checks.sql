-- Checks the rows V583's constraints skipped, without blocking writes (KAN-69).
ALTER TABLE users VALIDATE CONSTRAINT ck_users_phone;
ALTER TABLE users VALIDATE CONSTRAINT ck_users_deleted_at;
