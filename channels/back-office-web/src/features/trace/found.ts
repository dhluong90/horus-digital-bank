import { t } from '../../i18n';

/** "1 payment found", or "3 payments found, newest first." */
export const foundWords = (n: number): string => (n === 1 ? t('search.foundOne') : t('search.found', { n }));
