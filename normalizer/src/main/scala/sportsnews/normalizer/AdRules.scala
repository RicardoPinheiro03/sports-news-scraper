package sportsnews.normalizer

import scala.util.matching.Regex

/** Names of classes and ids. A name is compared as a whole: `ad` is not a part of `js-ad-target`.
  * Names and patterns are written in small letters, with one `-` where a page has `-`, `_` or `__`.
  */
final case class BoxNames(names: Set[String], patterns: Set[Regex]):
  def ++(other: BoxNames): BoxNames = BoxNames(names ++ other.names, patterns ++ other.patterns)

  def contains(name: String): Boolean = names(name) || patterns.exists(_.matches(name))

object BoxNames:
  val empty: BoxNames = BoxNames(Set.empty, Set.empty)

/** What a class or an id says about an element. The first one wins over the others. */
enum NameKind:
  case Article, Advert, Text, Box, Unknown

/** What is not part of the article. Only data, so that a new rule needs no new code.
  *
  * Labels and lines are written in small letters, without accents and without punctuation at the
  * ends. The page text is compared in the same form.
  *
  * @param elements
  *   HTML elements that never hold article text
  * @param advertNames
  *   classes and ids that can only mean an advert
  * @param boxNames
  *   classes and ids of boxes with shares, related news or perhaps ads. A box with much text is
  *   kept, because its name can also be used for a part of the article.
  * @param articleNames
  *   classes and ids that can only mean article text. They win over all others.
  * @param textNames
  *   general names, mostly of article text. They win over `boxNames`, but not over `advertNames`.
  * @param readAlsoLabels
  *   the start of a line that sends the reader to another article
  * @param adLines
  *   lines that are removed when they hold nothing else
  */
final case class AdRules(
    elements: Set[String],
    advertNames: BoxNames,
    boxNames: BoxNames,
    articleNames: Set[String],
    textNames: Set[String],
    readAlsoLabels: Set[String],
    adLines: Set[String]
):
  /** For the whole value of a `class` or an `id`. */
  def kindOf(value: String): NameKind =
    AdRules.namesOf(value).map(kindOfName).minByOption(_.ordinal).getOrElse(NameKind.Unknown)

  private def kindOfName(name: String): NameKind =
    if articleNames(name) then NameKind.Article
    else if advertNames.contains(name) then NameKind.Advert
    else if textNames(name) then NameKind.Text
    else if boxNames.contains(name) then NameKind.Box
    else NameKind.Unknown

  def ++(other: AdRules): AdRules = AdRules(
    elements ++ other.elements,
    advertNames ++ other.advertNames,
    boxNames ++ other.boxNames,
    articleNames ++ other.articleNames,
    textNames ++ other.textNames,
    readAlsoLabels ++ other.readAlsoLabels,
    adLines ++ other.adLines
  )

object AdRules:
  val empty: AdRules =
    AdRules(Set.empty, BoxNames.empty, BoxNames.empty, Set.empty, Set.empty, Set.empty, Set.empty)

  val general: AdRules = AdRules(
    elements = Set(
      "script",
      "title",
      "style",
      "noscript",
      "template",
      "iframe",
      "object",
      "embed",
      "form",
      "button",
      "input",
      "select",
      "textarea",
      "svg",
      "video",
      "audio",
      "canvas",
      "nav",
      "aside",
      // The caption of an image. We do not show images.
      "figcaption"
    ),
    advertNames = BoxNames(
      Set(
        "adsbygoogle",
        "advertisement",
        "advertising",
        "banner-ad",
        "banner-ads",
        "banner-pub",
        "banner-publicidade",
        "google-ad",
        "google-ads",
        "publicidade"
      ),
      Set(
        "(div-)?gpt-ad(-.*)?".r,
        "google-ads?-(iframe|container|slot|\\d).*".r,
        "(ad|publicidade)-(banner|block|box|container|placeholder|slot|unit|wrapper)(-\\d+)?".r,
        "ad-(top|bottom|middle|sidebar)(-\\d+)?".r,
        "publicidade-\\d+".r
      )
    ),
    boxNames = BoxNames(
      Set(
        "ad",
        "addthis",
        "addtoany",
        "ads",
        "advert",
        "adverts",
        "article-tags",
        "artigos-relacionados",
        "banner",
        "botoes-partilha",
        "comentarios",
        "comments",
        "conteudos-relacionados",
        "disqus-thread",
        "fb-comments",
        "lista-tags",
        "newsletter",
        "newsletter-box",
        "newsletter-form",
        "newsletter-signup",
        "noticias-relacionadas",
        "outbrain",
        "partilha",
        "partilhar",
        "post-tags",
        "pub",
        "relacionadas",
        "relacionados",
        "related",
        "related-articles",
        "related-content",
        "related-links",
        "related-news",
        "related-posts",
        "related-stories",
        "share",
        "share-bar",
        "share-buttons",
        "share-links",
        "share-tools",
        "sharethis",
        "sharing",
        "social",
        "social-bar",
        "social-buttons",
        "social-icons",
        "social-links",
        "social-share",
        "social-share-buttons",
        "social-sharing",
        "taboola",
        "tag-list",
        "tags",
        "tags-list"
      ),
      Set("(ad|pub|banner)-\\d+".r, "(taboola|outbrain)-.*".r)
    ),
    articleNames = Set(
      "article-body",
      "article-content",
      "article-text",
      "articlebody",
      "corpo-artigo",
      "corpo-noticia",
      "entry-content",
      "news-body",
      "news-content",
      "noticia-corpo",
      "noticia-texto",
      "post-body",
      "post-content",
      "story-body",
      "texto-noticia"
    ),
    textNames = Set("body", "content", "conteudo", "corpo", "text", "texto"),
    readAlsoLabels = Set(
      "leia ainda",
      "leia mais",
      "leia tambem",
      "ler tambem",
      "noticias relacionadas",
      "relacionadas",
      "saiba mais",
      "veja tambem",
      "ver tambem"
    ),
    adLines = Set(
      "continua apos a publicidade",
      "continua depois da publicidade",
      "pub",
      "publicidade",
      "subscreva a newsletter",
      "subscreva a nossa newsletter",
      // The link in an Instagram post. The words and the author of the post stay.
      "ver esta publicacao no instagram"
    )
  )

  /** Extra rules for one website. Add a rule only after you saw it on a page. */
  val extras: Map[String, AdRules] = Map(
    // The link around a card with another article, in the middle of the text. Seen on 2026-12-25.
    // It would also remove another short element with this name.
    "abola" -> empty.copy(boxNames = BoxNames(Set("group/article"), Set.empty)),
    "record" -> empty
  )

  def forWebsite(website: String): AdRules = general ++ extras.getOrElse(website, empty)

  /** The names in a class or an id, in the form of [[BoxNames]]. */
  def namesOf(value: String): Vector[String] =
    spaces.split(value.toLowerCase).toVector.filter(_.nonEmpty).map(dashes.replaceAllIn(_, "-"))

  private val spaces = "\\s+".r
  private val dashes = "[-_]+".r
