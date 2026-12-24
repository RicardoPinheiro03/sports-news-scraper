// The newspapers from PRODUCT.md. This list only says where a link may go.
// Which websites the scraper may read is decided in docs/SOURCES.md.
const NEWSPAPER_DOMAINS = ['abola.pt', 'record.pt', 'ojogo.pt'];

/** Return the address when it is safe to open, or null. See "XSS" in SECURITY.md. */
export function safeArticleUrl(address: string): string | null {
  if (!URL.canParse(address)) return null;
  const url = new URL(address);
  const known = NEWSPAPER_DOMAINS.some(
    (domain) => url.hostname === domain || url.hostname.endsWith(`.${domain}`),
  );
  const plain = url.port === '' && url.username === '' && url.password === '';
  return url.protocol === 'https:' && known && plain ? url.href : null;
}
