import { useEffect, useRef } from 'react';
import { Link } from 'react-router';
import './workspace-navigation.css';

export interface WorkspaceDestination {
  id: string;
  label: string;
  to: string;
  count?: number;
}

/** Real section links remain visible, support browser navigation, and never hide labels in a select. */
export function WorkspaceNavigation({ label, active, destinations, className = '' }: {
  label: string;
  active: string;
  destinations: WorkspaceDestination[];
  className?: string;
}) {
  const navigation = useRef<HTMLElement>(null);
  useEffect(() => {
    const strip = navigation.current;
    const link = strip?.querySelector<HTMLElement>('[aria-current="page"]');
    // Keep a deep-linked section visible on a phone without scrolling the document.
    if (!strip || !link || strip.scrollWidth <= strip.clientWidth) return;
    if (link.offsetLeft < strip.scrollLeft || link.offsetLeft + link.offsetWidth > strip.scrollLeft + strip.clientWidth) {
      strip.scrollLeft = link.offsetLeft + (link.offsetWidth - strip.clientWidth) / 2;
    }
  }, [active, label]);
  return <nav ref={navigation} className={`workspace-navigation ${className}`.trim()} aria-label={label}>
    {destinations.map((destination) => <Link key={destination.id} to={destination.to}
      className="workspace-destination" aria-current={destination.id === active ? 'page' : undefined}>
      <span>{destination.label}</span>
      {(destination.count ?? 0) > 0 && <small>{destination.count}</small>}
    </Link>)}
  </nav>;
}
