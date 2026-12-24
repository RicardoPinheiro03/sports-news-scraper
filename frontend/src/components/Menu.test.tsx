import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Named } from '../api/types';
import { ALL } from '../filters';
import { LEAGUES } from '../test/articles';
import { Menu } from './Menu';

afterEach(() => vi.restoreAllMocks());

/** jsdom has no layout: each row is 300px wide and each entry 100px, at `left`. */
function placeEntries(left: number) {
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    return this.tagName === 'UL' ? new DOMRect(0, 0, 300, 44) : new DOMRect(left, 0, 100, 44);
  });
}

const row = () => screen.getByRole('link', { name: 'Liga Europa' }).closest('ul');

/** The browser decides if a focus is visible: yes for the keyboard, no for the mouse. */
function focus(link: HTMLElement, visible: boolean) {
  const matches = link.matches.bind(link);
  vi.spyOn(link, 'matches').mockImplementation((selector) =>
    selector === ':focus-visible' ? visible : matches(selector),
  );
  fireEvent.focus(link);
}

describe('menu', () => {
  it.each(['ctrlKey', 'metaKey', 'shiftKey', 'altKey'])(
    'leaves a click with %s to the browser',
    (key) => {
      const onSelect = vi.fn();
      render(<Menu leagues={LEAGUES} selected={ALL} onSelect={onSelect} />);
      const link = screen.getByRole('link', { name: 'Benfica' });
      // False would mean that the click was cancelled.
      expect(fireEvent.click(link, { [key]: true })).toBe(true);
      expect(onSelect).not.toHaveBeenCalled();
    },
  );

  it('scrolls the row to a selected entry that is out of view', () => {
    placeEntries(500);
    render(
      <Menu
        leagues={LEAGUES}
        selected={{ kind: 'league', id: 'liga-europa' }}
        onSelect={vi.fn()}
      />,
    );
    // 300px to the edge, and the 40px of padding that jsdom gives a list.
    expect(row()?.scrollLeft).toBe(340);
  });

  it('leaves the row when the selected entry is in view', () => {
    placeEntries(100);
    render(
      <Menu
        leagues={LEAGUES}
        selected={{ kind: 'league', id: 'liga-europa' }}
        onSelect={vi.fn()}
      />,
    );
    expect(row()?.scrollLeft).toBe(0);
  });

  it('scrolls to the selected league also when the leagues arrive later', () => {
    placeEntries(500);
    const menu = (leagues: Named[] | null) => (
      <Menu leagues={leagues} selected={{ kind: 'league', id: 'liga-europa' }} onSelect={vi.fn()} />
    );
    const { rerender } = render(menu(null));
    rerender(menu(LEAGUES));
    expect(row()?.scrollLeft).toBe(340);
  });

  it('does not move the clubs again when the leagues arrive', () => {
    placeEntries(500);
    const menu = (leagues: Named[] | null) => (
      <Menu leagues={leagues} selected={{ kind: 'club', id: 'sporting' }} onSelect={vi.fn()} />
    );
    const { rerender } = render(menu(null));
    const clubs = screen.getByRole('link', { name: 'Sporting' }).closest('ul');
    if (!clubs) throw new Error('The menu has no row of clubs');
    expect(clubs.scrollLeft).toBe(340);
    // The user scrolls back.
    clubs.scrollLeft = 0;
    rerender(menu(LEAGUES));
    expect(clubs.scrollLeft).toBe(0);
  });

  it('scrolls the row to an entry that gets the focus from the keyboard', () => {
    render(<Menu leagues={LEAGUES} selected={ALL} onSelect={vi.fn()} />);
    placeEntries(500);
    const link = screen.getByRole('link', { name: 'Liga Europa' });
    const clubs = screen.getByRole('link', { name: 'Benfica' }).closest('ul');
    const before = clubs?.scrollLeft;
    focus(link, true);
    expect(row()?.scrollLeft).toBe(340);
    // The other row stays where it was.
    expect(clubs?.scrollLeft).toBe(before);
  });

  it('leaves the row under a pressed mouse button', () => {
    render(<Menu leagues={LEAGUES} selected={ALL} onSelect={vi.fn()} />);
    placeEntries(500);
    const link = screen.getByRole('link', { name: 'Liga Europa' });
    focus(link, false);
    expect(row()?.scrollLeft).toBe(0);
  });

  it.each([
    ['loading', null],
    ['empty', []],
  ])('has only the clubs while the list of leagues is %s', (_name, leagues) => {
    render(<Menu leagues={leagues} selected={ALL} onSelect={vi.fn()} />);
    expect(screen.getAllByRole('link')).toHaveLength(4);
    expect(screen.queryByRole('region', { name: 'Competições' })).toBeNull();
  });
});
