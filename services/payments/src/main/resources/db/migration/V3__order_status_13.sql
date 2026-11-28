ALTER TABLE pay_order DROP CONSTRAINT IF EXISTS pay_order_status_check;
ALTER TABLE pay_order ADD CONSTRAINT pay_order_status_check CHECK (
    status IN (
        'CREATED', 'INITIATED', 'PENDING_REVIEW', 'BLOCKED', 'PENDING_AUTH', 'EXPIRED',
        'RESERVED', 'SCHEDULED', 'SENT', 'UNKNOWN', 'COMPLETED', 'REJECTED', 'FAILED', 'RETURNED'
    )
);
