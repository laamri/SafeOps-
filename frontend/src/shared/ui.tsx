import type { FormEvent, ReactNode } from 'react';
import { Link } from 'wouter';
import { QRCodeSVG } from 'qrcode.react';
import { Activity, CircleHelp, Lock, X } from 'lucide-react';
import type { ModuleCode, Plan, PlanCode } from '../api';
import { errorText, useT, type TKey } from '../i18n';

export function Button({ children, onClick, kind = 'dark', className = '', type = 'button', disabled = false, testId }: {
  children: ReactNode; onClick?: () => void; kind?: 'dark' | 'light' | 'teal' | 'plain'; className?: string;
  type?: 'button' | 'submit'; disabled?: boolean; testId?: string;
}) {
  const style = kind === 'dark' ? 'btn-dark' : kind === 'light' ? 'btn-light' : kind === 'teal' ? 'btn-teal' : 'plain-button';
  return <button type={type} onClick={onClick} disabled={disabled} className={`${style} ${className}`} data-testid={testId}>{children}</button>;
}

export function Brand({ dark = false, href = '/' }: { dark?: boolean; href?: string }) {
  return (
    <Link href={href} className="brand" data-testid="link-home">
      <span className="brand-mark"><i /><i /><i /><i /></span>
      <span className={`brand-word ${dark ? 'dark' : ''}`}>tiko<span>.</span></span>
    </Link>
  );
}

export type Tone = 'green' | 'amber' | 'red' | 'gray';
export function Pill({ children, tone = 'green' }: { children: ReactNode; tone?: Tone }) {
  return <span className={`status-pill tone-${tone}`}>{children}</span>;
}

export function SectionTitle({ eyebrow, title, sub }: { eyebrow?: string; title: string; sub?: string }) {
  return <div className="section-title">{eyebrow && <div className="label">{eyebrow}</div>}<h1>{title}</h1>{sub && <p className="muted">{sub}</p>}</div>;
}

export function StatTile({ title, value, sub, icon }: { title: string; value: string; sub?: string; icon: ReactNode }) {
  return <article className="stat-tile soft-card"><div className="stat-top"><span>{title}</span><i className="teal-text">{icon}</i></div><b>{value}</b>{sub && <small>{sub}</small>}</article>;
}

/** Marks example data (the customer pages: still on the prototype store). */
export function PrototypeTag() {
  const t = useT();
  return <span className="proto-tag" title={t('proto.tagHint')}>{t('proto.tag')}</span>;
}

export const planName = (t: ReturnType<typeof useT>, code: PlanCode) => t(`plan.${code}` as TKey);

/** The cheapest plan that contains a module: what the "included in ..." badge names. */
export function lowestPlanWith(module: ModuleCode, plans: Plan[] | undefined): PlanCode | null {
  return [...(plans ?? [])].sort((a, b) => a.rank - b.rank).find(p => p.modules.includes(module))?.code ?? null;
}

export function LockedBadge({ plan }: { plan: PlanCode | null }) {
  const t = useT();
  return <span className="lock-badge" data-testid="locked-badge"><Lock size={12} />{plan ? t('module.includedIn', { plan: planName(t, plan) }) : t('module.notActive')}</span>;
}

export function ErrorNote({ error, title }: { error: unknown; title?: string }) {
  const t = useT();
  if (!error) return null;
  return <div className="offline-alert" role="alert"><Activity size={17} /><div><b>{title ?? t('common.actionFailed')}</b><span>{errorText(t, error)}</span></div></div>;
}

export function ConfirmDialog({ title, message, confirm, onClose, onConfirm }: { title: string; message: string; confirm: string; onClose: () => void; onConfirm: () => void }) {
  const t = useT();
  return (
    <div className="overlay" onMouseDown={e => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="confirm-modal glass" role="dialog" aria-modal="true" aria-labelledby="confirm-heading">
        <button className="modal-x" onClick={onClose} aria-label={t('common.close')}><X size={17} /></button>
        <span className="confirm-symbol"><CircleHelp size={22} /></span>
        <h2 id="confirm-heading">{title}</h2>
        <p>{message}</p>
        <div className="modal-actions"><Button kind="light" onClick={onClose}>{t('common.keep')}</Button><button className="btn-danger" onClick={onConfirm}>{confirm}</button></div>
      </div>
    </div>
  );
}

export function Modal({ eyebrow, title, onClose, onSubmit, submitLabel, busy, error, children }: {
  eyebrow: string; title: string; onClose: () => void; onSubmit: (data: FormData) => void;
  submitLabel: string; busy?: boolean; error?: unknown; children: ReactNode;
}) {
  const t = useT();
  const submit = (e: FormEvent<HTMLFormElement>) => { e.preventDefault(); onSubmit(new FormData(e.currentTarget)); };
  return (
    <div className="overlay">
      <form className="confirm-modal glass create-modal" onSubmit={submit}>
        <button type="button" className="modal-x" onClick={onClose} aria-label={t('common.close')}><X size={17} /></button>
        <div className="label">{eyebrow}</div>
        <h2>{title}</h2>
        {children}
        <ErrorNote error={error} />
        <div className="modal-actions">
          <button type="button" className="btn-light" onClick={onClose}>{t('common.cancel')}</button>
          <button type="submit" className="btn-teal" disabled={busy}>{busy ? t('common.saving') : submitLabel}</button>
        </div>
      </form>
    </div>
  );
}

export function QueueQrCode({ code, size = 88 }: { code: string; size?: number }) {
  const url = new URL('/queue/' + encodeURIComponent(code), window.location.origin);
  return <QRCodeSVG className="qr-box" value={url.href} size={size} marginSize={4} aria-hidden="true" />;
}

export function downloadText(filename: string, text: string) {
  const url = URL.createObjectURL(new Blob([text], { type: 'text/csv;charset=utf-8' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  link.click();
  URL.revokeObjectURL(url);
}
