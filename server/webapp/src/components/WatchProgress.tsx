// Thin "continue watching" bar. Mirrors WatchProgress.kt.

import { useCssVars } from '../lib/cssVars';
import { t } from '../i18n';
import { Icon } from './Icons';

export function WatchProgressBar({ fraction, mint, over, className = '' }: {
  fraction: number;
  mint?: boolean;
  over?: boolean;
  className?: string;
}) {
  const fill = useCssVars({ '--fill': Math.min(1, Math.max(0, fraction)) });
  return (
    <div className={`progress-track ${className}`.trim()}>
      <div ref={fill} className={`progress-fill${mint ? ' mint' : ''}${over ? ' over' : ''}`} />
    </div>
  );
}

export function isWatchedInList(fraction: number | undefined): boolean {
  return fraction != null && fraction >= 0.9;
}

export function WatchedBadge() {
  return <span className="watched-badge"><Icon name="check" />{t('detail.watchedStatus')}</span>;
}

export function ListWatchProgress({ fraction }: { fraction?: number }) {
  if (fraction == null) return null;
  return isWatchedInList(fraction) ? <WatchedBadge /> : <WatchProgressBar fraction={fraction} />;
}
