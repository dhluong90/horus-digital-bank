-- New-device cooling-off (#302, D-103, D-104). The case keeps the device the payment was made from (named by the verified token)
-- and, when the cooling-off refused it, when payments open again, so the customer is told one time and the audit can show why.
ALTER TABLE prc_payment_case ADD COLUMN device_id text;
ALTER TABLE prc_payment_case ADD COLUMN opens_at timestamptz;
