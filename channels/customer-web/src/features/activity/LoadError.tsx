import { t } from '../../i18n';

/** A read that failed: say so plainly and offer one retry. No codes reach the screen. */
export function LoadError({ title, onRetry }: { title: string; onRetry: () => void }) {
  return (
    <div className="content">
      <div className="emptyst" role="alert">
        <h2>{title}</h2>
        <p>{t('activity.error.body')}</p>
        <button type="button" className="btn outline small" onClick={onRetry} style={{ marginTop: 16 }}>
          {t('common.retry')}
        </button>
      </div>
    </div>
  );
}
