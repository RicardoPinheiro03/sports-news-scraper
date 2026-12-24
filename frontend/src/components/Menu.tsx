import { useEffect, useRef, type FocusEvent, type MouseEvent } from 'react';
import type { Filter, Named } from '../api/types';
import { ALL, CLUBS, filterName, filterToHref } from '../filters';

interface Props {
  /** Null while they load. */
  leagues: Named[] | null;
  selected: Filter;
  onSelect: (filter: Filter) => void;
}

/**
 * On a phone the rows scroll sideways, so an entry can be out of view.
 * Only its own row moves: `scrollIntoView` could also move the page.
 */
function showInRow(link: Element) {
  const row = link.closest('ul');
  if (!row) return;
  const entry = link.getBoundingClientRect();
  const view = row.getBoundingClientRect();
  const gutter = parseFloat(getComputedStyle(row).paddingLeft) || 0;
  if (entry.left < view.left + gutter) row.scrollLeft -= view.left + gutter - entry.left;
  else if (entry.right > view.right - gutter) row.scrollLeft += entry.right - view.right + gutter;
}

/** A row that moves under a pressed mouse button would lose the click, so only for the keyboard. */
function showFocused({ currentTarget }: FocusEvent) {
  if (currentTarget.matches(':focus-visible')) showInRow(currentTarget);
}

export function Menu({ leagues, selected, onSelect }: Props) {
  const current = filterToHref(selected);
  const groups: { title: string; filters: Filter[] }[] = [
    { title: 'Clubes', filters: [ALL, ...CLUBS.map(({ id }): Filter => ({ kind: 'club', id }))] },
  ];
  if (leagues && leagues.length > 0) {
    const filters = leagues.map(({ id }): Filter => ({ kind: 'league', id }));
    groups.push({ title: 'Competições', filters });
  }
  // A selected league gets its entry only when the leagues arrive.
  const shown = groups.some(({ filters }) => filters.some((f) => filterToHref(f) === current));
  const menu = useRef<HTMLElement>(null);

  useEffect(() => {
    const link = menu.current?.querySelector('[aria-current]');
    if (link) showInRow(link);
  }, [current, shown]);

  function open(event: MouseEvent, filter: Filter) {
    // Let the browser open a new tab when the user asks for one.
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    onSelect(filter);
  }

  return (
    <nav ref={menu} className="menu" aria-label="Filtrar notícias">
      {groups.map(({ title, filters }) => (
        <section key={title} aria-label={title}>
          <h2>{title}</h2>
          <ul>
            {filters.map((filter) => {
              const href = filterToHref(filter);
              return (
                <li key={href}>
                  <a
                    href={href}
                    aria-current={href === current ? 'page' : undefined}
                    onFocus={showFocused}
                    onClick={(event) => open(event, filter)}
                  >
                    {filter.kind === 'club' && <span className="dot" data-club={filter.id} />}
                    {filter.kind === 'all' ? 'Todas' : filterName(filter, leagues)}
                  </a>
                </li>
              );
            })}
          </ul>
        </section>
      ))}
    </nav>
  );
}
