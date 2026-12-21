import { useEffect, useRef } from 'react';
import { useLocation, useNavigationType } from 'react-router';

const scrollOffsets = new Map<string, number>();

export function useScreenTransition() {
  const { key, pathname, state } = useLocation();
  const episodeSwitch = /^\/watch\/[^/]+$/.test(pathname) && typeof state?.episodePlaybackKey === 'string';
  const navigationType = useNavigationType();
  const mainRef = useRef<HTMLElement>(null);
  const previous = useRef<{ key: string; pathname: string } | null>(null);

  useEffect(() => {
    // Replacing a search query gives the same screen a new history key on every keystroke.
    // Retire the old key without moving focus, the caret or the scroll position.
    const replaced = navigationType === 'REPLACE' ? previous.current : null;
    if (replaced) scrollOffsets.delete(replaced.key);
    previous.current = { key, pathname };
    if (!episodeSwitch && replaced?.pathname !== pathname) {
      window.scrollTo({ top: navigationType === 'POP' ? scrollOffsets.get(key) ?? 0 : 0 });
      mainRef.current?.focus({ preventScroll: true });
    }
    const remember = () => scrollOffsets.set(key, window.scrollY);
    window.addEventListener('scroll', remember, { passive: true });
    return () => {
      remember();
      window.removeEventListener('scroll', remember);
    };
  }, [key, pathname, navigationType, episodeSwitch]);
  return mainRef;
}
