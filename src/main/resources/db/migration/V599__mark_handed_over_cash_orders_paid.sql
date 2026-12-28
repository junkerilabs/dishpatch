-- Handing over an order that is paid in person now records its payment (KAN-403). Orders handed
-- over before that still read as unpaid, so they catch up here. The version moves too, as with
-- every change to an order, so nobody saves over it from an older copy.
UPDATE orders
   SET payment_status = 'PAID',
       version = version + 1
 WHERE payment_method <> 'ONLINE'
   AND status IN ('PICKED_UP', 'DELIVERED')
   AND payment_status = 'PENDING';
