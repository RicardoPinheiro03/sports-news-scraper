package sportsnews.normalizer

import java.text.Normalizer
import java.util.regex.Matcher

import scala.annotation.tailrec
import scala.util.matching.Regex

import org.jsoup.nodes.Entities
import org.jsoup.parser.Parser

/** Turns raw text of a web page into one line of clean plain text, without changing its words. */
object TextCleaner:

  def clean(raw: String): CleanText =
    // The repair needs the control characters and special spaces, so it runs before they go away.
    val repaired = Mojibake.repair(removeTags(decodeCodes(decodeCodes(raw))))
    val value = composeAccents(removeHidden(repaired))
    CleanText(value, if hasLostCharacters(value) then Set(Warning.LostCharacters) else Set.empty)

  /** A name ends with `;`, or where it cannot go on. So `&notícia` and `?a=1&copy=2` stay. */
  private val htmlCode: Regex =
    ("&(?:#[0-9]++;?|#[xX][0-9a-fA-F]++;?|" +
      """([a-zA-Z][a-zA-Z0-9]*+)(?:;|(?![\p{L}\p{N}=])))""").r

  private def decodeCodes(text: String): String =
    htmlCode.replaceAllIn(
      text,
      code =>
        // Without this check jsoup decodes the start of an unknown name.
        val isKnown = code.group(1) == null || Entities.isNamedEntity(code.group(1))
        Matcher.quoteReplacement(
          if isKnown then Parser.unescapeEntities(code.matched, false) else code.matched
        )
    )

  /** Words after the name must look like attributes, so `a <b e c> d` stays. */
  private val inlineTag: Regex =
    ("(?i)</?(?:(br|p)|a|abbr|b|big|cite|del|em|font|i|ins|mark|q|s|small|span|strike|strong|" +
      """sub|sup|u|wbr)(?:\s++[a-z][a-z0-9:_-]*+\s*+=[^<>]*+)?+\s*+/?>""").r

  private def removeTags(text: String): String =
    inlineTag.replaceAllIn(text, tag => if tag.group(1) == null then "" else " ")

  private val ReplacementCharacter = 0xfffd
  private val ZeroWidthJoiner = 0x200d
  private val BlackFlag = 0x1f3f4

  /** The flags of England, Scotland and Wales are a black flag and hidden letters. */
  private val regionFlags: Vector[String] = Vector("gbeng", "gbsct", "gbwls").map { region =>
    val hiddenLetters = region.map(letter => Character.toString(0xe0000 + letter)).mkString
    Character.toString(BlackFlag) + hiddenLetters + Character.toString(0xe007f)
  }

  /** Removes hidden characters, and makes one normal space of all spaces and line ends. */
  private def removeHidden(text: String): String =
    val out = new StringBuilder(text.length)

    @tailrec
    def loop(index: Int, spaceBefore: Boolean): Unit =
      if index < text.length then
        val char = text.codePointAt(index)
        val next = index + Character.charCount(char)
        val flag =
          if char == BlackFlag then regionFlags.find(text.startsWith(_, index)) else None
        if isSpace(char) then loop(next, spaceBefore = true)
        else if isHidden(char) && !isPartOfEmoji(char, lastOf(out), text, next) then
          loop(next, spaceBefore)
        else
          if spaceBefore && out.nonEmpty then out.append(' ')
          val visible = if isLoneSurrogate(char) then ReplacementCharacter else char
          val written = flag.getOrElse(Character.toString(visible))
          out.append(written)
          loop(index + flag.fold(Character.charCount(char))(_.length), spaceBefore = false)

    loop(0, spaceBefore = false)
    out.toString

  private def lastOf(out: StringBuilder): Int =
    if out.isEmpty then 0 else out.underlying.codePointBefore(out.length)

  private def isSpace(char: Int): Boolean =
    Character.isSpaceChar(char) || (char >= '\t' && char <= '\r') || char == 0x85

  private def isHidden(char: Int): Boolean =
    val kind = Character.getType(char)
    val isNonCharacter = (char & 0xfffe) == 0xfffe || (char >= 0xfdd0 && char <= 0xfdef)
    kind == Character.CONTROL || kind == Character.FORMAT || isNonCharacter ||
    isVariationSelector(char) || char == 0x34f

  private def isVariationSelector(char: Int): Boolean =
    (char >= 0xfe00 && char <= 0xfe0f) || (char >= 0xe0100 && char <= 0xe01ef)

  private def isLoneSurrogate(char: Int): Boolean =
    Character.getType(char) == Character.SURROGATE

  private def isPartOfEmoji(char: Int, previous: Int, text: String, next: Int): Boolean =
    val afterEmoji =
      Character.isExtendedPictographic(previous) || Character.isEmojiModifier(previous)
    char match
      case ZeroWidthJoiner =>
        (afterEmoji || previous == 0xfe0f) && next < text.length &&
        Character.isExtendedPictographic(text.codePointAt(next))
      case 0xfe0e | 0xfe0f => afterEmoji || (next < text.length && text.charAt(next) == '\u20e3')
      case _               => false

  /** Unicode calls 30 accents on one letter the limit for real text (UAX 15). Without a limit, a
    * hostile text with a million accents would keep Java busy for minutes.
    */
  private val tooManyAccents: Regex = """(\p{M}{30})\p{M}++""".r

  /** NFC only. NFKC would change `º`, `½` and `…`. */
  private def composeAccents(text: String): String =
    Normalizer.normalize(tooManyAccents.replaceAllIn(text, "$1"), Normalizer.Form.NFC)

  private def hasLostCharacters(text: String): Boolean =
    text.indexOf(ReplacementCharacter) >= 0 ||
      text.split(' ').exists { word =>
        (1 until word.length - 1).exists { index =>
          word.charAt(index) == '?' && isInsideWord(word.charAt(index - 1), word.charAt(index + 1))
        } && !isWebAddress(word)
      }

  /** `https://a.pt/x?v=1`, `www.a.pt?v=1` or `a.pt/x?v=1`, where the `?` is correct. */
  private def isWebAddress(word: String): Boolean =
    webAddressStart.findPrefixOf(word.takeWhile(_ != '?')).isDefined

  private val webAddressStart: Regex =
    """[^\p{L}\p{N}]*+(?:(?:\p{L}++:)?https?://|www\.|[\p{L}\p{N}-]++(?:\.[\p{L}\p{N}-]++)++/)""".r

  /** In `ganha?Talvez` only a space is missing: a small letter never stands before a capital. */
  private def isInsideWord(before: Char, after: Char): Boolean =
    before.isLetter && after.isLetter && !(before.isLower && after.isUpper)
