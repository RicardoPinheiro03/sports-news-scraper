package sportsnews.normalizer

/** What is not part of the article. Only data, so that a new rule needs no new code.
  *
  * Labels and lines are written in small letters, without accents and without punctuation at the
  * ends. The page text is compared in the same form.
  *
  * @param elements
  *   HTML elements that never hold article text
  * @param boxWords
  *   words in a class or an id that mark a box with ads, shares or related news
  * @param readAlsoLabels
  *   the start of a line that sends the reader to another article
  * @param adLines
  *   lines that are removed when they hold nothing else
  */
final case class AdRules(
    elements: Set[String],
    boxWords: Set[String],
    readAlsoLabels: Set[String],
    adLines: Set[String]
):
  def ++(other: AdRules): AdRules = AdRules(
    elements ++ other.elements,
    boxWords ++ other.boxWords,
    readAlsoLabels ++ other.readAlsoLabels,
    adLines ++ other.adLines
  )

object AdRules:
  val empty: AdRules = AdRules(Set.empty, Set.empty, Set.empty, Set.empty)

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
    boxWords = Set(
      "ad",
      "ads",
      "adsbygoogle",
      "advert",
      "adverts",
      "advertisement",
      "advertising",
      "banner",
      "comentarios",
      "comments",
      "newsletter",
      "outbrain",
      "partilha",
      "partilhar",
      "pub",
      "publicidade",
      "related",
      "relacionadas",
      "relacionados",
      "share",
      "sharing",
      "social",
      "taboola",
      "tags"
    ),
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
      "subscreva a nossa newsletter"
    )
  )

  /** Extra rules for one website. They are empty for now, because we have not seen the real ad
    * markup of these websites yet. Add a rule only after you saw it on a page.
    */
  val extras: Map[String, AdRules] = Map(
    "abola" -> empty,
    "record" -> empty
  )

  def forWebsite(website: String): AdRules = general ++ extras.getOrElse(website, empty)

  /** Words that change the meaning of a box word next to them. `no-ads` or `comments-open`
    * describes the article around it, and `social-embed` can be a post that the article quotes.
    */
  private val before = Set("category", "has", "no", "not", "sem", "tag", "with", "without")
  private val after = Set("closed", "disabled", "embed", "enabled", "free", "open")

  /** True if a class or id has one of the box words as a full word: `ad-top`, but not `header`. */
  def marksBox(classOrId: String, boxWords: Set[String]): Boolean =
    classOrId.toLowerCase.split("\\s+").exists { name =>
      val words = name.split("[-_]+").toVector
      words.indices.exists { i =>
        boxWords(words(i)) &&
        !words.lift(i - 1).exists(before) &&
        !words.lift(i + 1).exists(after)
      }
    }
