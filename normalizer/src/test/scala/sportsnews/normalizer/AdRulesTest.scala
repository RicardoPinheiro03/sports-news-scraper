package sportsnews.normalizer

class AdRulesTest extends munit.FunSuite:

  private val rules = AdRules.general

  private def names(classes: String, id: String = "") =
    AdRules.namesOf(classes) ++ AdRules.namesOf(id)
  private def isAdvert(classes: String) = names(classes).exists(rules.advertNames.contains)
  private def isBox(classes: String) = names(classes).exists(rules.boxNames.contains)

  test("the names are the full classes and the id, in one form"):
    assertEquals(
      names(" Share__Buttons\n js-ad_target ", "Pub_1"),
      Vector("share-buttons", "js-ad-target", "pub-1")
    )
    assertEquals(names("  ", ""), Vector.empty)

  List(
    "PUBLICIDADE",
    "box adsbygoogle",
    "ad-slot",
    "ad-slot-2",
    "ad-container",
    "ad_wrapper",
    "google-ads",
    "google_ads_iframe_/123/x",
    "div-gpt-ad-123-0",
    "gpt-ad",
    "banner-publicidade",
    "publicidade-1",
    "ad-top",
    "ad_bottom",
    "ad-middle",
    "ad-sidebar",
    "ad-top-2"
  ).foreach(name => test(s"'$name' can only be an advert")(assert(isAdvert(name))))

  List(
    "ad",
    "article ads",
    "pub_1",
    "banner",
    "news related",
    "related-news",
    "noticias-relacionadas",
    "share__buttons",
    "taboola-below",
    "newsletter",
    "comentarios",
    "tags"
  ).foreach(name => test(s"'$name' is a box")(assert(isBox(name) && !isAdvert(name))))

  List(
    "",
    "-_-",
    "header",
    "read-more-text",
    "publico",
    "badge",
    "no-ads",
    "has-related",
    "js-ad-target",
    "pub-date",
    "banner-top-margin",
    "tag-responsabilidade-social",
    "social-media-post",
    "social-embed",
    "ad-topico",
    "comentarios-de-amorim",
    "publicidade-enganosa",
    "google-ads-vence-processo",
    "tag-publicidade category-social"
  ).foreach(name => test(s"'$name' is not a box")(assert(!isAdvert(name) && !isBox(name))))

  test("the clearest name wins"):
    val cases = List(
      "ad-slot article-body" -> NameKind.Article,
      "content ad-container" -> NameKind.Advert,
      "related Content" -> NameKind.Text,
      "x related" -> NameKind.Box,
      "x" -> NameKind.Unknown,
      "" -> NameKind.Unknown
    )
    for (value, kind) <- cases do assertEquals(rules.kindOf(value), kind, value)

  test("Record and an unknown website use the general rules"):
    List("record", "outro", "").foreach: website =>
      assertEquals(AdRules.forWebsite(website), AdRules.general)

  test("only A Bola has the card with another article"):
    assertEquals(AdRules.forWebsite("abola").kindOf("group/article relative"), NameKind.Box)
    assertEquals(AdRules.general.kindOf("group/article relative"), NameKind.Unknown)

  test("extra rules are added to the general ones"):
    val extra = AdRules(
      Set("x-box"),
      BoxNames(Set("anuncio"), Set("anuncio-\\d+".r)),
      BoxNames(Set("caixa"), Set.empty),
      Set("materia"),
      Set("miolo"),
      Set("a seguir"),
      Set("fim")
    )
    val both = AdRules.general ++ extra
    assert(both.elements("x-box") && both.elements("script"))
    assert(both.advertNames.contains("anuncio-7") && both.advertNames.contains("ad-slot"))
    assert(both.boxNames.contains("caixa") && both.boxNames.contains("ad"))
    assert(both.articleNames("materia") && both.articleNames("article-body"))
    assert(both.textNames("miolo") && both.textNames("texto"))
    assert(both.readAlsoLabels("a seguir") && both.readAlsoLabels("leia mais"))
    assert(both.adLines("fim") && both.adLines("pub"))

  test("labels are written in the form that the page text is compared in"):
    (AdRules.general.readAlsoLabels ++ AdRules.general.adLines).foreach: label =>
      assert(label.matches("[a-z]+( [a-z]+)*"), label)

  test("names are written in the form that the page names are compared in"):
    val all =
      rules.advertNames.names ++ rules.boxNames.names ++ rules.articleNames ++ rules.textNames
    all.foreach(name => assertEquals(names(name), Vector(name)))
