import type { Article } from '../api/types';
import { articleTime, formatTime } from '../dates';
import { clubName } from '../filters';
import { safeArticleUrl } from '../links';

export function ArticleRow({ article }: { article: Article }) {
  const url = safeArticleUrl(article.url);
  const time = articleTime(article);

  return (
    <article>
      <time dateTime={time.toISOString()}>{formatTime(time)}</time>
      <div>
        <h3>
          {url === null ? (
            article.title
          ) : (
            <a href={url} target="_blank" rel="noopener noreferrer">
              {article.title}
              <span className="hidden"> (abre o site do jornal)</span>
            </a>
          )}
        </h3>
        <p className="details">
          <span className="newspaper">{article.newspaper}</span>
          {article.clubs.map((club) => (
            <span key={club}>
              <span className="dot" data-club={club} />
              {clubName(club)}
            </span>
          ))}
          {article.isPremium && <span className="premium">Só para assinantes</span>}
          {url === null && <span>Ligação indisponível</span>}
        </p>
      </div>
    </article>
  );
}
