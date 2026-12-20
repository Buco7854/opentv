import { useCallback } from 'react';

/** Apply on every node attachment, even when the value stayed the same across a gap. */
export function useCssVar<E extends HTMLElement = HTMLDivElement>(name: string, value: string | number) {
  return useCallback((element: E | null) => {
    element?.style.setProperty(name, String(value));
  }, [name, value]);
}
