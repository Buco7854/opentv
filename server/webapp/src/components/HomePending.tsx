import { t } from '../i18n';
import './home-pending.css';

// Keep the first frame independent of the lazy Home route and of any account data.
export function HomePending() {
  return <div className="library-home" role="status" aria-label={t('common.working')}>
    <FeaturePending />
    <ShelfPending />
  </div>;
}

export function FeaturePending() {
  return <div className="feature-pending" aria-hidden="true">
    <span /><span /><span />
  </div>;
}

export function ShelfPending({ live = false, heading = true }: { live?: boolean; heading?: boolean }) {
  return <div className={live ? 'shelf-pending live' : 'shelf-pending'} aria-hidden="true">
    {heading && <span />}
    <div>{Array.from({ length: 6 }, (_, index) => <span key={index} />)}</div>
  </div>;
}
