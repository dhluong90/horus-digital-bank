import { useRef, useState } from 'react';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { t } from '../../i18n';

/** The browser's barcode reader, where it exists. It is not in the standard type library. */
interface BarcodeDetectorLike {
  detect(image: ImageBitmap): Promise<Array<{ rawValue: string }>>;
}
declare global {
  interface Window {
    BarcodeDetector?: new (options: { formats: string[] }) => BarcodeDetectorLike;
  }
}

async function readPhoto(file: File): Promise<string | null> {
  const Detector = window.BarcodeDetector;
  if (!Detector) return null;
  const found = await new Detector({ formats: ['qr_code'] }).detect(await createImageBitmap(file));
  return found[0]?.rawValue ?? null;
}

/** Scan to pay: read the code from a photo where the browser can, or paste its text. */
export function QrEntry(props: { text: string; onText: (v: string) => void; checking: boolean; onBack: () => void; onNext: () => void }) {
  const file = useRef<HTMLInputElement>(null);
  const [photoFailed, setPhotoFailed] = useState(false);
  const canRead = typeof window !== 'undefined' && !!window.BarcodeDetector;
  const ok = props.text.trim().length > 0;
  return (
    <div className="view">
      <AppBar title={t('qr.title')} onBack={props.onBack} />
      <div className="content">
        <div className="scanframe" aria-hidden="true">
          <Icon name="scan" />
        </div>
        <p className="hint centered">{t('qr.hint')}</p>
        <label className="caps fieldlbl" htmlFor="qr-text">
          {t('qr.paste')}
        </label>
        <div className="field">
          <textarea
            id="qr-text"
            autoComplete="off"
            spellCheck={false}
            placeholder={t('qr.pastePh')}
            value={props.text}
            onChange={(e) => {
              setPhotoFailed(false);
              props.onText(e.target.value);
            }}
          />
        </div>
        {photoFailed ? (
          <p className="hint error" role="alert">
            {t('qr.photoFail')}
          </p>
        ) : null}
      </div>
      <Dock>
        <button type="button" className="btn primary" disabled={!ok || props.checking} onClick={props.onNext}>
          {props.checking ? t('qr.reading') : t('qr.read')}
        </button>
        {canRead ? (
          <>
            <input
              ref={file}
              type="file"
              accept="image/*"
              hidden
              aria-label={t('qr.photo')}
              onChange={(e) => {
                const f = e.target.files?.[0];
                if (!f) return;
                readPhoto(f).then(
                  (v) => (v ? props.onText(v) : setPhotoFailed(true)),
                  () => setPhotoFailed(true),
                );
                e.target.value = '';
              }}
            />
            <button type="button" className="btn outline" onClick={() => file.current?.click()}>
              {t('qr.photo')}
            </button>
          </>
        ) : null}
      </Dock>
    </div>
  );
}
