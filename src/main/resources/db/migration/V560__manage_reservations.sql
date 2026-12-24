-- Staff keep the bookings (KAN-305): a phone booking may have no email, a party can be seated,
-- completed or a no-show, and a location can turn its own booking emails off.
ALTER TABLE reservations
    ALTER COLUMN guest_email DROP NOT NULL,
    DROP CONSTRAINT ck_reservations_status,
    ADD CONSTRAINT ck_reservations_status CHECK (
        status IN ('BOOKED', 'SEATED', 'COMPLETED', 'NO_SHOW', 'CANCELLED')
    );

ALTER TABLE reservation_settings
    ADD COLUMN booking_emails boolean NOT NULL DEFAULT true;
