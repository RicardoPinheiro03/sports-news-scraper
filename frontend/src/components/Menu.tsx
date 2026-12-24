import type { MouseEvent } from 'react';
import type { Filter } from '../api/types';
import { ALL, CLUBS, filterName, filterToHref, LEAGUES } from '../filters';

interface Props {
  selected: Filter;
  onSelect: (filter: Filter) => void;
}

const GROUPS: { title: string; filters: Filter[] }[] = [
  { title: 'Clubes', filters: [ALL, ...CLUBS.map(({ id }): Filter => ({ kind: 'club', id }))] },
  { title: 'Competições', filters: LEAGUES.map(({ id }): Filter => ({ kind: 'league', id })) },
];

export function Menu({ selected, onSelect }: Props) {
  const current = filterToHref(selected);

  function open(event: MouseEvent, filter: Filter) {
    // Let the browser open a new tab when the user asks for one.
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    onSelect(filter);
  }

  return (
    <nav className="menu" aria-label="Filtrar notícias">
      {GROUPS.map(({ title, filters }) => (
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
                    onClick={(event) => open(event, filter)}
                  >
                    {filter.kind === 'club' && <span className="dot" data-club={filter.id} />}
                    {filter.kind === 'all' ? 'Todas' : filterName(filter)}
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
