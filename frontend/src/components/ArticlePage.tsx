import { useEffect, useRef, useState } from 'react';
import {
  ArticleNotFoundError,
  SignInRequiredError,
  type ContentPart,
  type FullArticle,
  type NewsApi,
} from '../api/types';
import { APP_NAME } from '../appName';
import { articleTime, formatDateTime } from '../dates';
import { safeArticleUrl } from '../links';
import { useClubName } from '../lists';
import { openInApp } from '../navigation';

interface Props {
  api: NewsApi;
  /** Null when the address has no valid article number. */
  id: number | null;
  /** The feed that the reader came from. */
  backHref: string;
  onBack: () => void;
}

type State =
  | { status: 'loading' | 'failed' | 'sign-in' | 'not-found' }
  | { status: 'ready'; article: FullArticle };

const HEADINGS = {
  loading: 'Notícia',
  failed: 'Notícia',
  'sign-in': 'Notícia',
  'not-found': 'Notícia não encontrada',
};

/** One article. Give it a new `key` when the id changes. */
export function ArticlePage({ api, id, backHref, onBack }: Props) {
  const [state, setState] = useState<State>({ status: id === null ? 'not-found' : 'loading' });
  const [attempt, setAttempt] = useState(0);
  const heading = useRef<HTMLHeadingElement>(null);
  const title = state.status === 'ready' ? state.article.title : HEADINGS[state.status];

  useEffect(() => {
    if (id === null) return;
    const controller = new AbortController();
    api
      .getArticle(id, controller.signal)
      .then((article) => {
        if (!controller.signal.aborted) setState({ status: 'ready', article });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (error instanceof SignInRequiredError) setState({ status: 'sign-in' });
        else if (error instanceof ArticleNotFoundError) setState({ status: 'not-found' });
        else setState({ status: 'failed' });
      });
    return () => controller.abort();
  }, [api, id, attempt]);

  useEffect(() => {
    document.title = `${title} | ${APP_NAME}`;
  }, [title]);

  useEffect(() => {
    // Do not take the focus from a reader who already moved on, such as to the menu.
    if (document.activeElement === document.body) heading.current?.focus({ preventScroll: true });
  }, [state.status]);

  function retry() {
    setState({ status: 'loading' });
    setAttempt((last) => last + 1);
  }

  return (
    <div className="full-article" aria-busy={state.status === 'loading'}>
      <a className="back" href={backHref} onClick={(event) => openInApp(event, onBack)}>
        <span aria-hidden="true">← </span>Voltar às notícias
      </a>

      {state.status === 'ready' ? (
        <Text article={state.article} heading={heading} />
      ) : (
        state.status !== 'loading' && (
          <h1 ref={heading} tabIndex={-1}>
            {title}
          </h1>
        )
      )}

      <div role="status">
        {state.status === 'loading' && <p className="message">A carregar a notícia…</p>}
        {state.status === 'not-found' && (
          <p className="message">Esta notícia não existe ou já não está disponível.</p>
        )}
        {state.status === 'sign-in' && (
          <p className="message">Para ver as notícias, carrega em Entrar no topo da página.</p>
        )}
        {state.status === 'failed' && (
          <p className="message">Não foi possível carregar a notícia. Tenta outra vez.</p>
        )}
      </div>

      {state.status === 'failed' && (
        <button type="button" className="button" onClick={retry}>
          Tentar de novo
        </button>
      )}
    </div>
  );
}

interface TextProps {
  article: FullArticle;
  heading: React.Ref<HTMLHeadingElement>;
}

function Text({ article, heading }: TextProps) {
  const url = safeArticleUrl(article.url);
  const time = articleTime(article);
  const clubName = useClubName();
  // Never show a text that only the newspaper may show, even if it arrives.
  const content = article.opensIn === 'newspaper' ? null : article.content;

  return (
    <>
      <p className="details">
        <span className="newspaper">{article.newspaper}</span>
        {article.clubs.map((club) => (
          <span key={club}>
            <span className="dot" data-club={club} />
            {clubName(club)}
          </span>
        ))}
        {article.isPremium && <span className="premium">Só para assinantes</span>}
        <time dateTime={time.toISOString()}>{formatDateTime(time)}</time>
      </p>
      <h1 ref={heading} tabIndex={-1}>
        {article.title}
      </h1>
      {!content?.length ? (
        <p className="message">
          {article.isPremium && content === null
            ? 'Esta notícia é só para assinantes do jornal. Para a ler, abre o site do jornal.'
            : 'Não temos o texto desta notícia. Para a ler, abre o site do jornal.'}
        </p>
      ) : (
        <div className="content">
          {content.map((part, index) => (
            <Part key={index} part={part} />
          ))}
        </div>
      )}
      {url === null ? (
        <p className="message">Ligação indisponível</p>
      ) : (
        <a className="button" href={url} target="_blank" rel="noopener noreferrer">
          Ler no site do jornal
          <span className="hidden"> (abre num novo separador)</span>
        </a>
      )}
    </>
  );
}

function Part({ part }: { part: ContentPart }) {
  switch (part.type) {
    case 'paragraph':
      return <p>{part.text}</p>;
    case 'subheading':
      return <h2>{part.text}</h2>;
    case 'quote':
      return <blockquote>{part.text}</blockquote>;
    case 'list': {
      const List = part.ordered ? 'ol' : 'ul';
      return (
        <List>
          {part.items.map((item, index) => (
            <li key={index}>{item}</li>
          ))}
        </List>
      );
    }
  }
}
