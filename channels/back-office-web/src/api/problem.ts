import { t, type MessageKey } from '../i18n';
import { en } from '../i18n/en';
import { ApiError } from './client';

/** What an operator reads when a call is refused: a title and one plain sentence. */
export interface ProblemWords {
  title: string;
  text: string;
  forbidden: boolean;
}

function wording(prefix: string, code: string | undefined): string | null {
  if (!code) return null;
  const key = `${prefix}.${code}`;
  return key in en ? t(key as MessageKey) : null;
}

/** The status class decides the fallback; the server's title and detail are never shown, as they are written for developers. */
function byStatus(status: number): { title: MessageKey; text: MessageKey } {
  if (status === 401 || status === 403) return { title: 'state.forbidden', text: 'state.forbiddenText' };
  if (status === 404) return { title: 'problem.notFound', text: 'problem.notFoundText' };
  if (status === 409 || status === 412) return { title: 'problem.conflict', text: 'problem.conflictText' };
  if (status >= 400 && status < 500) return { title: 'problem.refused', text: 'problem.refusedText' };
  return { title: 'state.failed', text: 'state.failedText' };
}

/**
 * Plain words for a failed call. A known problem code has its own sentence; a validation refusal names the field it is about when
 * the wording table knows it; anything else falls back on the status class. Raw validator text never reaches the screen.
 */
export function problemWords(error: unknown): ProblemWords {
  if (!(error instanceof ApiError)) {
    const fallback = byStatus(500);
    return { title: t(fallback.title), text: t(fallback.text), forbidden: false };
  }
  const { status, code } = error;
  const base = byStatus(status);
  const field = error.problem.violations?.[0]?.field;
  const text = wording('problem.code', code) ?? wording('problem.field', field) ?? t(base.text);
  return { title: t(base.title), text, forbidden: status === 401 || status === 403 };
}
