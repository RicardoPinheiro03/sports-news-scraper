import { describe, expect, it } from 'vitest';
import { safeArticleUrl } from './links';

describe('safeArticleUrl', () => {
  it.each(['https://www.abola.pt/noticias/x?a=1', 'https://record.pt/', 'https://www.ojogo.pt/x'])(
    'opens %s',
    (address) => {
      expect(safeArticleUrl(address)).toBe(address);
    },
  );

  it.each([
    'http://www.record.pt/x',
    'javascript:alert(1)',
    'https://record.pt.evil.test/x',
    'https://notrecord.pt/x',
    'https://record.pt@evil.test/',
    'https://user:pass@record.pt/',
    'https://record.pt:8443/',
    '//record.pt/x',
    '/x',
    '',
  ])('refuses "%s"', (address) => {
    expect(safeArticleUrl(address)).toBeNull();
  });
});
