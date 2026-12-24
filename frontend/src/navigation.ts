import { createContext, type MouseEvent } from 'react';

/** Opens an article inside the app. */
export const OpenArticleContext = createContext<((id: number) => void) | null>(null);

export function articleHref(id: number): string {
  return `/artigo/${id}`;
}

/** Run `open` instead of the link, unless the user asks the browser for a new tab. */
export function openInApp(event: MouseEvent, open: () => void) {
  if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
  event.preventDefault();
  open();
}
