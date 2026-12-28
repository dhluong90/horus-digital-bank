import { t } from '../i18n';

/** What a page shows was read before, and could not be read again. The page keeps it, says so, and asks again by itself. */
export function StaleNote({ of, text }: { of: ReadonlyArray<{ isError: boolean; data: unknown }>; text?: string }) {
  const stale = of.some((q) => q.isError && q.data !== undefined);
  return <div role="status">{stale ? <p className="stalenote">{text ?? t('common.stale')}</p> : null}</div>;
}
