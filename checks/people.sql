-- A few more people for the demo restaurant, who sign in with its password.
WITH staff AS (
  SELECT u.tenant_id, u.password_hash, l.location_id
  FROM users u JOIN user_locations l ON l.user_id = u.id
  WHERE u.email = 'staff@demo.example'
), more AS (
  INSERT INTO users (id, tenant_id, email, password_hash, name, email_verified_at)
  SELECT gen_random_uuid(), tenant_id, lower(split_part(name, ' ', 1)) || '@demo.example', password_hash, name, now()
  FROM staff, unnest(ARRAY['Maya Rai', 'Dev Shah', 'Priya Lama']) AS name
  RETURNING id, tenant_id
), roles AS (
  INSERT INTO user_roles (id, tenant_id, user_id, role)
  SELECT gen_random_uuid(), tenant_id, id, 'STAFF' FROM more RETURNING id
)
INSERT INTO user_locations (id, tenant_id, user_id, location_id)
SELECT gen_random_uuid(), more.tenant_id, more.id, staff.location_id FROM more, staff;
