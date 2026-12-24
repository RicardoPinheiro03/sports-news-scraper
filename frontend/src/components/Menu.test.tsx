import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ALL } from '../filters';
import { Menu } from './Menu';

afterEach(() => vi.restoreAllMocks());

/** jsdom has no layout: each row is 300px wide and each entry 100px, at `left`. */
function placeEntries(left: number) {
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    return this.tagName === 'UL' ? new DOMRect(0, 0, 300, 44) : new DOMRect(left, 0, 100, 44);
  });
}

const row = () => screen.getByRole('link', { name: 'Liga Europa' }).closest('ul');

describe('menu', () => {
  it.each(['ctrlKey', 'metaKey', 'shiftKey', 'altKey'])(
    'leaves a click with %s to the browser',
    (key) => {
      const onSelect = vi.fn();
      render(<Menu selected={ALL} onSelect={onSelect} />);
      const link = screen.getByRole('link', { name: 'Benfica' });
      // False would mean that the click was cancelled.
      expect(fireEvent.click(link, { [key]: true })).toBe(true);
      expect(onSelect).not.toHaveBeenCalled();
    },
  );

  it('scrolls the row to a selected entry that is out of view', () => {
    placeEntries(500);
    render(<Menu selected={{ kind: 'league', id: 'liga-europa' }} onSelect={vi.fn()} />);
    // 300px to the edge, and the 40px of padding that jsdom gives a list.
    expect(row()?.scrollLeft).toBe(340);
  });

  it('leaves the row when the selected entry is in view', () => {
    placeEntries(100);
    render(<Menu selected={{ kind: 'league', id: 'liga-europa' }} onSelect={vi.fn()} />);
    expect(row()?.scrollLeft).toBe(0);
  });
});
