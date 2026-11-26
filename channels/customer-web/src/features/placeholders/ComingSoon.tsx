import { Icon, type IconName } from '../../components/Icon';
import { t, type MessageKey } from '../../i18n';

/** A calm holding state for parts of the app that arrive after the first release. */
export function ComingSoon({ icon, line }: { icon: IconName; line: MessageKey }) {
  return (
    <div className="content">
      <div className="emptyst">
        <span className="tile">
          <Icon name={icon} />
        </span>
        <h2>{t('soon.title')}</h2>
        <p>{t(line)}</p>
        <p className="small" style={{ marginTop: 8 }}>
          {t('soon.body')}
        </p>
      </div>
    </div>
  );
}
