import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import type { Article } from '../api/types';
import { ClubsContext } from '../lists';
import { OpenArticleContext } from '../navigation';
import { article } from '../test/articles';
import { ArticleRow } from './ArticleRow';

function show(changes: Partial<Article> = {}) {
  const onOpen = vi.fn();
  render(
    <OpenArticleContext value={onOpen}>
      <ArticleRow article={article({ id: 7, ...changes })} />
    </OpenArticleContext>,
  );
  return onOpen;
}

describe('ArticleRow', () => {
  it('opens a free article in the app, in the same tab', async () => {
    const onOpen = show();
    const link = screen.getByRole('link', { name: 'Título de teste' });
    expect(link).toHaveAttribute('href', '/artigo/7');
    expect(link).not.toHaveAttribute('target');
    await userEvent.click(link);
    expect(onOpen).toHaveBeenCalledExactlyOnceWith(7);
  });

  it.each(['ctrlKey', 'metaKey', 'shiftKey', 'altKey'])(
    'leaves a click with %s to the browser',
    (key) => {
      const onOpen = show();
      // jsdom cannot open pages, so stop it here, after the handlers of React.
      let stoppedByApp: boolean | undefined;
      const look = (event: Event) => {
        stoppedByApp = event.defaultPrevented;
        event.preventDefault();
      };
      document.addEventListener('click', look, { once: true });
      fireEvent.click(screen.getByRole('link'), { [key]: true });
      expect(stoppedByApp).toBe(false);
      expect(onOpen).not.toHaveBeenCalled();
    },
  );

  it('opens a free article in the app also when its address is unsafe', () => {
    show({ url: 'javascript:alert(1)' });
    expect(screen.getByRole('link')).toHaveAttribute('href', '/artigo/7');
    expect(screen.queryByText('Ligação indisponível')).toBeNull();
  });

  it.each([true, false, null])(
    'opens the newspaper when it has the text (isPremium %s)',
    (isPremium) => {
      show({ isPremium, opensIn: 'newspaper' });
      const link = screen.getByRole('link', { name: /Título de teste/ });
      expect(link).toHaveAttribute('href', 'https://www.record.pt/teste');
      expect(link).toHaveAttribute('target', '_blank');
      expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    },
  );

  it.each([true, null])('opens the app when it has the text (isPremium %s)', (isPremium) => {
    show({ isPremium, opensIn: 'app' });
    expect(screen.getByRole('link')).toHaveAttribute('href', '/artigo/7');
    expect(screen.queryAllByText('Só para assinantes')).toHaveLength(isPremium ? 1 : 0);
  });

  it('shows the name of a club, or its id when the API has no name', () => {
    render(
      <ClubsContext value={[{ id: 'braga', name: 'Braga' }]}>
        <ArticleRow article={article({ clubs: ['braga', 'arouca'] })} />
      </ClubsContext>,
    );
    expect(screen.getByText('Braga')).toBeVisible();
    expect(screen.getByText('arouca')).toBeVisible();
  });

  it('has no link for a premium article with an unsafe address', () => {
    show({ isPremium: true, opensIn: 'newspaper', url: 'https://example.org/' });
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.getByText('Ligação indisponível')).toBeVisible();
  });
});
