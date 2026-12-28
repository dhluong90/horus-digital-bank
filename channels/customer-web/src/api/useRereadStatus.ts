import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchPayment } from './queries';
import type { PaymentStatus } from './types';

/** Reads one payment's status when asked, for a sheet whose pushed status lacked what it has to show. */
export function useRereadStatus(paymentId: string): { data: PaymentStatus | undefined; reading: boolean; reread: () => void } {
  const [data, setData] = useState<PaymentStatus | undefined>();
  const [reading, setReading] = useState(false);
  const open = useRef(true);
  useEffect(() => {
    open.current = true;
    return () => {
      open.current = false;
    };
  }, []);
  const reread = useCallback(() => {
    setReading(true);
    fetchPayment(paymentId).then(
      ({ payment }) => {
        if (!open.current) return;
        setData(payment);
        setReading(false);
      },
      () => {
        if (open.current) setReading(false);
      },
    );
  }, [paymentId]);
  return { data, reading, reread };
}
