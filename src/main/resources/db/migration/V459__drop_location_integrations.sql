-- Locations no longer keep their own Stripe keys or webhook secrets (KAN-232): every Stripe call
-- goes through the platform's client to the location's connected account (KAN-215), and webhooks
-- arrive at the platform's Connect endpoint (KAN-217). Stripe was the only provider, so the table
-- goes. There is no customer data to keep (product owner, Dec 21).
DROP TABLE location_integrations;
