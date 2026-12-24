package sportsnews.normalizer

class AdRulesTest extends munit.FunSuite:

  private def marks(name: String): Boolean = AdRules.marksBox(name, AdRules.general.boxWords)

  List(
    "ad",
    "article ads",
    "ad-top",
    "box_pub",
    "PUBLICIDADE",
    "is-ad",
    "news related",
    "noticias-relacionadas",
    "share__buttons",
    "taboola-below",
    "adsbygoogle"
  ).foreach(name => test(s"'$name' marks a box")(assert(marks(name))))

  List(
    "",
    "   ",
    "-_-",
    "header",
    "lead",
    "read-more-text",
    "shadow",
    "publico",
    "adepto",
    "badge",
    "download",
    "no-ads",
    "has-related",
    "comments-open",
    "share-enabled",
    "ad-free",
    "tag-publicidade category-social",
    "social-embed"
  ).foreach(name => test(s"'$name' does not mark a box")(assert(!marks(name))))

  test("the words before and after count only inside the same class name"):
    assert(marks("no ads"))
    assert(marks("ads open"))

  test("both websites and an unknown one use the general rules"):
    List("abola", "record", "outro", "").foreach: website =>
      assertEquals(AdRules.forWebsite(website), AdRules.general)

  test("extra rules are added to the general ones"):
    val extra = AdRules(Set("x-box"), Set("caixa"), Set("a seguir"), Set("fim"))
    val both = AdRules.general ++ extra
    assert(both.elements("x-box") && both.elements("script"))
    assert(both.boxWords("caixa") && both.boxWords("ad"))
    assert(both.readAlsoLabels("a seguir") && both.readAlsoLabels("leia mais"))
    assert(both.adLines("fim") && both.adLines("pub"))

  test("labels are written in the form that the page text is compared in"):
    (AdRules.general.readAlsoLabels ++ AdRules.general.adLines).foreach: label =>
      assert(label.matches("[a-z]+( [a-z]+)*"), label)
