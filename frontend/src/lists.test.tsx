import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { NewsApiError, type Named, type NewsApi } from './api/types';
import { ClubsContext, useClubName, useLists } from './lists';
import { fakeApi, LEAGUES } from './test/articles';

describe('useClubName', () => {
  const names = (clubs: Named[]) =>
    renderHook(useClubName, {
      wrapper: ({ children }) => <ClubsContext value={clubs}>{children}</ClubsContext>,
    }).result.current;

  it('uses the names of the API first', () => {
    const name = names([
      { id: 'braga', name: 'Braga' },
      { id: 'porto', name: 'Porto da API' },
    ]);
    expect(name('braga')).toBe('Braga');
    expect(name('porto')).toBe('Porto da API');
  });

  it('knows the three big clubs without the API, and shows the id of others', () => {
    const name = names([]);
    expect(name('porto')).toBe('FC Porto');
    expect(name('braga')).toBe('braga');
  });
});

describe('useLists', () => {
  it('loads both lists once', async () => {
    const api = fakeApi();
    const { result, rerender } = renderHook(() => useLists(api));
    expect(result.current).toEqual({ leagues: null, clubs: [] });
    await waitFor(() =>
      expect(result.current).toEqual({ leagues: LEAGUES, clubs: [{ id: 'braga', name: 'Braga' }] }),
    );
    rerender();
    expect(api.listLeagues).toHaveBeenCalledOnce();
    expect(api.listClubs).toHaveBeenCalledOnce();
  });

  it('keeps one list when the other fails', async () => {
    const broken = async () => Promise.reject(new NewsApiError('broken'));
    const noLeagues = renderHook((api: NewsApi) => useLists(api), {
      initialProps: fakeApi({ listLeagues: broken }),
    });
    await waitFor(() => expect(noLeagues.result.current.clubs).toHaveLength(1));
    expect(noLeagues.result.current.leagues).toEqual([]);

    const noClubs = renderHook((api: NewsApi) => useLists(api), {
      initialProps: fakeApi({ listClubs: broken }),
    });
    await waitFor(() => expect(noClubs.result.current.leagues).toEqual(LEAGUES));
    expect(noClubs.result.current.clubs).toEqual([]);
  });

  it('keeps the names when a new API does not give them', async () => {
    const { result, rerender } = renderHook((api: NewsApi) => useLists(api), {
      initialProps: fakeApi(),
    });
    await waitFor(() => expect(result.current.leagues).toEqual(LEAGUES));
    const broken = vi.fn(async () => Promise.reject(new NewsApiError('broken')));
    rerender(fakeApi({ listLeagues: broken, listClubs: broken }));
    await act(async () => undefined);
    expect(broken).toHaveBeenCalledTimes(2);
    expect(result.current).toEqual({ leagues: LEAGUES, clubs: [{ id: 'braga', name: 'Braga' }] });
  });

  it('waits again for the leagues of a new API after a failure', async () => {
    const broken = async () => Promise.reject(new NewsApiError('broken'));
    const { result, rerender } = renderHook((api: NewsApi) => useLists(api), {
      initialProps: fakeApi({ listLeagues: broken }),
    });
    await waitFor(() => expect(result.current.leagues).toEqual([]));
    rerender(fakeApi());
    expect(result.current.leagues).toBeNull();
    await waitFor(() => expect(result.current.leagues).toEqual(LEAGUES));
  });

  it('stops the requests when the page closes', async () => {
    const forever = () => new Promise<Named[]>(() => undefined);
    const listLeagues = vi.fn<NewsApi['listLeagues']>(forever);
    const listClubs = vi.fn<NewsApi['listClubs']>(forever);
    const api = fakeApi({ listLeagues, listClubs });
    const { unmount } = renderHook(() => useLists(api));
    const signals = [listLeagues.mock.calls[0]?.[0], listClubs.mock.calls[0]?.[0]];
    expect(signals.map((signal) => signal?.aborted)).toEqual([false, false]);
    act(() => unmount());
    expect(signals.map((signal) => signal?.aborted)).toEqual([true, true]);
  });
});
