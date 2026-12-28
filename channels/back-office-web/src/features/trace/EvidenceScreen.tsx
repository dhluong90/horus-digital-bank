import { useState } from 'react';
import { useSession } from '../../auth/AuthContext';
import { appConfig, SCOPE } from '../../config';
import { Icon } from '../../components/Icon';
import { Link } from '../../components/Link';
import { Panes } from '../../components/Shell';
import { Kv, LoadError, ProblemNote, Skeleton } from '../../components/parts';
import { t, type MessageKey } from '../../i18n';
import { word } from '../../labels';
import { formatMoney } from '../../money';
import { formatWhen } from '../../time';
import { useExportEvidence, useIntentKey, useTrace } from '../../api/queries';
import { ApiError, type Schemas } from '../../api/client';
import { countByKind, KINDS, ruleVersion } from './traceModel';

/** Saves the evidence the API returned as a file. The server holds the audit event and the fingerprint. */
function download(file: Schemas['PaymentEvidence']): void {
  const blob = new Blob([JSON.stringify(file, null, 2)], { type: 'application/json' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = file.fileName;
  document.body.append(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

export function EvidenceScreen({ paymentId }: { paymentId: string }) {
  const me = useSession();
  const trace = useTrace(paymentId);
  const exporter = useExportEvidence();
  const intent = useIntentKey();
  const reasons = appConfig().evidenceReasons;
  const [reason, setReason] = useState(reasons[0] ?? '');
  const [unmasked, setUnmasked] = useState(false);
  const steps = trace.data?.steps ?? [];
  const counts = countByKind(steps);
  const rules = steps.map(ruleVersion).filter((r) => r !== null);
  const done = exporter.data;
  const reasonRefused = exporter.error instanceof ApiError && exporter.error.problem.violations?.[0]?.field === 'reason';
  const canUnmask = me.scopes.has(SCOPE.check);

  const list = (
    <>
      <div className="phead">
        <h2>{t('evidence.title')}</h2>
        <p>{t('evidence.sub')}</p>
      </div>
      {KINDS.map((k) => (
        <div key={k} className="check">
          <Icon name="check" />
          <span>{t(`trace.kind.${k}` as MessageKey)}</span>
          <span className="c">{counts[k]}</span>
        </div>
      ))}
      <p className="hint" style={{ padding: '12px 20px' }}>
        {t('evidence.masked')}
      </p>
    </>
  );

  const side = (
    <>
      <div>
        <h2 className="sh">{t('evidence.export')}</h2>
        <p className="hint">{t('evidence.exportSub')}</p>
      </div>
      <div className="field">
        <label htmlFor="ev-reason">{t('evidence.reason')}</label>
        <select id="ev-reason" className="select input" value={reason} onChange={(e) => setReason(e.target.value)}>
          {reasons.map((r) => (
            <option key={r} value={r}>
              {r}
            </option>
          ))}
        </select>
      </div>
      {canUnmask ? (
        <label style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
          <input type="checkbox" checked={unmasked} onChange={(e) => setUnmasked(e.target.checked)} />
          <span>{t('evidence.unmasked')}</span>
        </label>
      ) : (
        <p className="hint">{t('evidence.viewerHint')}</p>
      )}
      <button
        type="button"
        className="btn primary block"
        disabled={exporter.isPending || !reason}
        data-testid="download"
        onClick={() =>
          exporter.mutate(
            { paymentId, key: intent.key(), reason, unmasked },
            {
              onSuccess: (file) => {
                intent.done();
                download(file);
              },
            },
          )
        }
      >
        <Icon name="down" size="sm" />
        {t('evidence.download')}
      </button>
      {reasonRefused ? (
        <div className="note stop" role="alert" data-testid="export-problem">
          <Icon name="warn" />
          <div>
            <b>{t('evidence.refused')}</b>
            <div>{t('evidence.refusedReason')}</div>
          </div>
        </div>
      ) : (
        <ProblemNote error={exporter.error} testId="export-problem" />
      )}
      {done ? (
        <div className="note" data-testid="logged">
          <Icon name="eye" size="sm" />
          <span>{t('evidence.logged', { name: done.exportedBy, role: done.exportedByRole, when: formatWhen(done.exportedAt) })}</span>
        </div>
      ) : null}
      <Link to={`/trace/${encodeURIComponent(paymentId)}`} className="btn ghost">
        {t('evidence.back')}
      </Link>
    </>
  );

  return (
    <Panes area="search" detail={t('evidence.crumb')} list={list} side={side}>
      <div className="mh">
        <h1>{t('evidence.preview')}</h1>
        <p>{t('evidence.previewSub')}</p>
      </div>
      {trace.isLoading ? <Skeleton /> : null}
      {trace.error ? <LoadError error={trace.error} /> : null}
      {trace.data ? (
        <div className="paper">
          <div className="caps">{t('evidence.paper')}</div>
          <h1 style={{ marginTop: 4 }}>{trace.data.hubReference ?? paymentId}</h1>
          <p className="muted num">{formatMoney({ currency: trace.data.currency, amountMinor: trace.data.amountMinor })}</p>
          <hr />
          <Kv k={t('evidence.result')}>{word('order.status', trace.data.status)}</Kv>
          <Kv k={t('evidence.created')}>{steps[0] ? formatWhen(steps[0].at) : '—'}</Kv>
          {trace.data.hubReference ? <Kv k={t('evidence.hubRef')}>{trace.data.hubReference}</Kv> : null}
          <Kv k={t('evidence.rules')}>{rules.length > 0 ? rules.map((r) => `${r.ruleSet} v${r.version}`).join(', ') : '—'}</Kv>
          <hr />
          <div className="caps">{t('evidence.fingerprint')}</div>
          {done ? (
            <div className="hash" data-testid="fingerprint">
              {done.fingerprint.replace(/(.{8})/g, '$1 ').trim()}
            </div>
          ) : (
            <p className="muted" data-testid="fingerprint">
              {t('evidence.fingerprintPending')}
            </p>
          )}
          <p className="hint">{t('evidence.fingerprintHint')}</p>
        </div>
      ) : null}
    </Panes>
  );
}
