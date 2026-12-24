import {
  ArticleNotFoundError,
  type Article,
  type ContentPart,
  type Named,
  type NewsApi,
} from './types';

const PAGE_SIZE = 10;
const MINUTE = 60_000;

const HOME_PAGES = {
  'A Bola': 'https://www.abola.pt/',
  Record: 'https://www.record.pt/',
  'O Jogo': 'https://www.ojogo.pt/',
};

const DEMO_LEAGUES: Named[] = [
  { id: 'primeira-liga', name: 'Primeira Liga' },
  { id: 'segunda-liga', name: 'Segunda Liga' },
  { id: 'taca-de-portugal', name: 'Taça de Portugal' },
  { id: 'liga-dos-campeoes', name: 'Liga dos Campeões' },
  { id: 'liga-europa', name: 'Liga Europa' },
];

const DEMO_CLUBS: Named[] = [
  { id: 'academico-de-viseu', name: 'Académico de Viseu' },
  { id: 'alverca', name: 'Alverca' },
  { id: 'arouca', name: 'Arouca' },
  { id: 'benfica', name: 'Benfica' },
  { id: 'braga', name: 'Braga' },
  { id: 'casa-pia', name: 'Casa Pia' },
  { id: 'estoril', name: 'Estoril' },
  { id: 'estrela-da-amadora', name: 'Estrela da Amadora' },
  { id: 'famalicao', name: 'Famalicão' },
  { id: 'porto', name: 'FC Porto' },
  { id: 'gil-vicente', name: 'Gil Vicente' },
  { id: 'maritimo', name: 'Marítimo' },
  { id: 'moreirense', name: 'Moreirense' },
  { id: 'nacional', name: 'Nacional' },
  { id: 'rio-ave', name: 'Rio Ave' },
  { id: 'santa-clara', name: 'Santa Clara' },
  { id: 'sporting', name: 'Sporting' },
  { id: 'vitoria-de-guimaraes', name: 'Vitória de Guimarães' },
];

interface DemoArticle {
  newspaper: keyof typeof HOME_PAGES;
  title: string;
  minutesAgo: number;
  clubs: string[];
  leagues: string[];
  isPremium?: boolean;
}

// All titles are made up. This repo is public, so real titles do not belong here.
const DEMO_ARTICLES: DemoArticle[] = [
  {
    newspaper: 'A Bola',
    title: 'Benfica prepara a próxima jornada com treino à porta fechada',
    minutesAgo: 6,
    clubs: ['benfica'],
    leagues: ['primeira-liga'],
  },
  {
    newspaper: 'Record',
    title: 'Como o Sporting mudou a saída de bola: a análise de três jogos',
    minutesAgo: 21,
    clubs: ['sporting'],
    leagues: ['primeira-liga'],
    isPremium: true,
  },
  {
    newspaper: 'O Jogo',
    title: 'FC Porto abre a venda de bilhetes para o próximo jogo no Dragão',
    minutesAgo: 38,
    clubs: ['porto'],
    leagues: ['primeira-liga'],
  },
  {
    newspaper: 'Record',
    title: 'Clássico entre Benfica e FC Porto já tem data e hora marcadas',
    minutesAgo: 64,
    clubs: ['benfica', 'porto'],
    leagues: ['primeira-liga'],
  },
  {
    newspaper: 'A Bola',
    title: 'Segunda Liga: luta pela subida continua aberta a cinco equipas',
    minutesAgo: 95,
    clubs: [],
    leagues: ['segunda-liga'],
  },
  {
    newspaper: 'O Jogo',
    title: 'Taça de Portugal: conheça o calendário da próxima eliminatória',
    minutesAgo: 140,
    clubs: [],
    leagues: ['taca-de-portugal'],
  },
  {
    newspaper: 'A Bola',
    title: 'Sporting viaja na véspera para o jogo da Liga dos Campeões',
    minutesAgo: 190,
    clubs: ['sporting'],
    leagues: ['liga-dos-campeoes'],
  },
  {
    newspaper: 'Record',
    title: 'Os números da formação do Benfica nos últimos cinco anos',
    minutesAgo: 260,
    clubs: ['benfica'],
    leagues: ['primeira-liga'],
    isPremium: true,
  },
  {
    newspaper: 'O Jogo',
    title: 'Liga Europa: FC Porto já conhece a equipa de arbitragem',
    minutesAgo: 410,
    clubs: ['porto'],
    leagues: ['liga-europa'],
  },
  {
    newspaper: 'A Bola',
    title: 'Primeira Liga: Braga já conhece o horário da próxima jornada',
    minutesAgo: 700,
    clubs: ['braga'],
    leagues: ['primeira-liga'],
  },
  {
    newspaper: 'Record',
    title: 'Dérbi de Lisboa: Benfica e Sporting com lotação quase esgotada',
    minutesAgo: 1_150,
    clubs: ['benfica', 'sporting'],
    leagues: ['primeira-liga'],
  },
  {
    newspaper: 'O Jogo',
    title: 'O plano do FC Porto para gerir o mês com mais jogos da época',
    minutesAgo: 1_420,
    clubs: ['porto'],
    leagues: ['primeira-liga', 'liga-europa'],
    isPremium: true,
  },
  {
    newspaper: 'A Bola',
    title: 'Liga dos Campeões: Benfica divulga informações para os adeptos',
    minutesAgo: 1_700,
    clubs: ['benfica'],
    leagues: ['liga-dos-campeoes'],
  },
  {
    newspaper: 'Record',
    title: 'Sporting recebe visita de escolas na academia',
    minutesAgo: 2_300,
    clubs: ['sporting'],
    leagues: [],
  },
  {
    newspaper: 'O Jogo',
    title: 'Taça de Portugal: Sporting joga a próxima eliminatória em casa',
    minutesAgo: 2_900,
    clubs: ['sporting'],
    leagues: ['taca-de-portugal'],
  },
  {
    newspaper: 'A Bola',
    title: 'Segunda Liga: jornada arranca na sexta-feira com dois jogos',
    minutesAgo: 3_600,
    clubs: [],
    leagues: ['segunda-liga'],
  },
];

// The same plainly made-up text for every free article. It says nothing about real people.
const DEMO_CONTENT: ContentPart[] = [
  {
    type: 'paragraph',
    text: 'Este é um texto de demonstração. Foi inventado para mostrar como se lê uma notícia na aplicação e não relata nada que tenha acontecido.',
  },
  {
    type: 'paragraph',
    text: 'Os parágrafos podem ser curtos.',
  },
  { type: 'subheading', text: 'Um subtítulo de exemplo' },
  {
    type: 'paragraph',
    text: 'Também podem ser mais longos, para se ver como o texto se ajusta a um ecrã de telemóvel ou de computador. A largura da linha é limitada, para a leitura ser confortável, e as cores acompanham o modo claro ou escuro do aparelho.',
  },
  { type: 'quote', text: 'Esta citação é um exemplo e não foi dita por ninguém.' },
  {
    type: 'list',
    ordered: false,
    items: ['Primeiro ponto de exemplo', 'Segundo ponto de exemplo'],
  },
  { type: 'list', ordered: true, items: ['Primeiro passo de exemplo', 'Segundo passo de exemplo'] },
  { type: 'paragraph', text: 'Fim do texto de demonstração.' },
];

/** Made-up news, to use the app before the backend exists. */
export function createDemoNewsApi(clock: () => Date): NewsApi {
  const start = clock().getTime();

  function toArticle(article: DemoArticle, id: number): Article {
    const time = new Date(start - article.minutesAgo * MINUTE);
    return {
      id,
      newspaper: article.newspaper,
      title: article.title,
      url: HOME_PAGES[article.newspaper],
      isPremium: article.isPremium ?? false,
      opensIn: article.isPremium ? 'newspaper' : 'app',
      publishedAt: time,
      firstSeenAt: time,
      clubs: article.clubs,
    };
  }

  return {
    listLeagues: async () => DEMO_LEAGUES,
    listClubs: async () => DEMO_CLUBS,
    async getArticle(id) {
      const found = DEMO_ARTICLES[id - 1];
      if (!found) throw new ArticleNotFoundError();
      const article = toArticle(found, id);
      return { ...article, content: article.opensIn === 'newspaper' ? null : DEMO_CONTENT };
    },
    async listArticles(filter, cursor) {
      const offset = Number(cursor ?? 0);
      const matches = DEMO_ARTICLES.map((article, index) => ({ article, id: index + 1 })).filter(
        ({ article }) =>
          filter.kind === 'all' ||
          (filter.kind === 'club' ? article.clubs : article.leagues).includes(filter.id),
      );
      const end = offset + PAGE_SIZE;
      return {
        articles: matches.slice(offset, end).map(({ article, id }) => toArticle(article, id)),
        nextCursor: end < matches.length ? String(end) : null,
      };
    },
  };
}
