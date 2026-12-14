-- #160: the expiry sweep looks across tenants for unpinned reservations past their expiry; the tenant-led index cannot serve that.
CREATE INDEX pay_limit_reservation_sweep_idx
    ON pay_limit_reservation (expires_at)
    WHERE status = 'RESERVED' AND pinned_at IS NULL;
