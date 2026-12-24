package sportsnews.normalizer

import scala.annotation.tailrec

/** Repairs UTF-8 text that was read as windows-1252 or latin-1, such as `JosÃ©` for `José`.
  *
  * Correct Portuguese in capitals can look the same: the bytes of `Ã` and a closing quote mark, at
  * the end of `“AMANHÃ ”` without the space, are also valid UTF-8, for `Ô`. So valid bytes are not
  * enough. Each broken letter is judged alone, by the characters next to it, and in doubt the text
  * stays. A broken word therefore never changes a correct word in the same text.
  */
private[normalizer] object Mojibake:

  /** What windows-1252 shows for the bytes 0x80 to 0x9F. Five of them have no character. */
  private val windows1252 =
    "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008dŽ\u008f\u0090‘’“”•–—˜™š›œ\u009džŸ"

  /** Characters that never come directly after a letter in correct text. */
  private val neverAfterLetter = "€‚ƒ„ˆ‰ŠŒŽ˜šœžŸ¡¢£¤¥¦§¬¯±µ¶¸¼½¾¿".toSet

  /** Second halves of the small letters é ê ó ú ô í î ð ò ù è. */
  private val smallLetterHalves = "©ª³º´\u00ad®°²¹¨".toSet

  /** Second halves of é ê ó, which end short words such as `é`, `Só`, `Fé` and `Vê`. */
  private val wordEndHalves = "©ª³".toSet

  /** Text can be broken more than once. */
  private val MaxPasses = 3

  /** `length` is the number of broken characters that stand for one real character. */
  private final case class Sequence(char: Int, length: Int)

  def repair(text: String): String = repair(text, MaxPasses)

  @tailrec
  private def repair(text: String, passes: Int): String =
    val repaired = repairOnce(text)
    if passes == 1 || repaired == text then repaired else repair(repaired, passes - 1)

  private def repairOnce(text: String): String =
    val out = new StringBuilder(text.length)
    val quotes = Quotes.of(text)

    @tailrec
    def loop(index: Int): Unit =
      if index < text.length then
        sequenceAt(text, index).filter(isBroken(text, index, _, out, quotes)) match
          case Some(sequence) =>
            out.append(Character.toString(sequence.char))
            if hasLostSpace(text, index) then out.append(' ')
            loop(index + sequence.length)
          case None =>
            out.append(text.charAt(index))
            loop(index + 1)

    loop(0)
    out.toString

  /** `Ã` and U+00A0 are a broken `à`. In `Ã\u00a0noite` something already joined the U+00A0 and the
    * space after it. Only `às`, `àquele` and `àquilo` have a letter directly after the `à`.
    */
  private def hasLostSpace(text: String, index: Int): Boolean =
    text.startsWith("Ã\u00a0", index) && isLetter(charAt(text, index + 2)) &&
      !(index > 0 && isLetter(text.charAt(index - 1))) &&
      !startsWithContraction(text.slice(index + 2, index + 6))

  private def startsWithContraction(rest: String): Boolean =
    rest.startsWith("quel") || rest.startsWith("quil") ||
      (rest.startsWith("s") && !rest.lift(1).exists(isLetter))

  /** Reads the characters at `index` as the bytes of one UTF-8 character.
    *
    * Only the first letters that matter here: `Â` for signs, `Ã` for western letters, `Ä` and `Å`
    * for names from central Europe, `Æ` and `Ë` for text that was broken twice, `â` and `ï` for
    * punctuation, `ð` for emoji. The others, such as `É` or `ã`, are common at the end of correct
    * words.
    */
  private def sequenceAt(text: String, index: Int): Option[Sequence] =
    text.charAt(index) match
      case first @ ('Â' | 'Ã' | 'Ä' | 'Å' | 'Æ' | 'Ë') => decode(text, index, first & 0x1f, 2)
      case first @ ('â' | 'ï')                         => decode(text, index, first & 0x0f, 3)
      case first @ 'ð'                                 => decode(text, index, first & 0x07, 4)
      case _                                           => None

  private def decode(text: String, index: Int, firstBits: Int, length: Int): Option[Sequence] =
    if index + length > text.length then None
    else
      (1 until length)
        .foldLeft(Option(firstBits)) { (bits, offset) =>
          bits.flatMap(high => lowBits(text.charAt(index + offset)).map(low => high << 6 | low))
        }
        .map(Sequence(_, length))

  /** The six bits of a UTF-8 byte that is not the first one. */
  private def lowBits(char: Char): Option[Int] =
    if char >= 0x80 && char <= 0xbf then Some(char & 0x3f)
    else Some(windows1252.indexOf(char.toInt)).filter(_ >= 0)

  private def isBroken(
      text: String,
      index: Int,
      sequence: Sequence,
      out: StringBuilder,
      quotes: Quotes
  ): Boolean =
    val second = text.charAt(index + 1)
    text.charAt(index) match
      // U+2000 to U+2008 are rare spaces. `â€…` is more likely a broken quote and a real `…`.
      case 'â' =>
        isNeverAfterLetter(second) && !(sequence.char >= 0x2000 && sequence.char <= 0x2008)
      case 'ï' => Set(0xfeff, 0xfffd, 0xfe0f).contains(sequence.char)
      // `ƒ` and `˜`, the halves of `Ã` and `‘`, in text that was broken twice.
      case 'Æ'   => second == '’' && charBefore(out, 1) == 'Ã'
      case 'Ë'   => second == 'œ'
      case 'ð'   => second == 'Ÿ' || second == '\u009f'
      case first =>
        val around = Around(
          first = first,
          second = second,
          before = charBefore(out, 1),
          beforeThat = charBefore(out, 2),
          after = charAt(text, index + 2)
        )
        if first == 'Â' then isBrokenSign(sequence.char, around)
        else isBrokenLetter(around, isQuoteMark = quotes.isMark(second, index))

  private final case class Around(
      first: Char,
      second: Char,
      before: Char,
      beforeThat: Char,
      after: Char
  )

  /** `Âº` for `º`. No Portuguese word ends in `Â`, so only a few cases are correct text. */
  private def isBrokenSign(sign: Int, around: Around): Boolean =
    import around.*
    val isQuotedLetter = before == '«' && second == '»'
    val isWordBreak = second == '\u00ad' && !isSmall(before) && isLetter(after)
    if sign < 0xa0 then isStrayControl(second) else !isQuotedLetter && !isWordBreak

  private def isBrokenLetter(around: Around, isQuoteMark: Boolean): Boolean =
    import around.*
    // `œ` and `Š` inside a text that was broken twice.
    val isBrokenTwice = first == 'Å' && (before == '€' || before == 'Ã')
    isNeverAfterLetter(second) || isSmall(before) || isBrokenTwice || {
      if isLetter(before) then isBrokenAfterCapital(around, isQuoteMark)
      else isBrokenAtWordStart(around, isQuoteMark)
    }

  /** `Ã“scar`, `Ã©`. A quoted letter `Ã` stays. */
  private def isBrokenAtWordStart(around: Around, isQuoteMark: Boolean): Boolean =
    import around.*
    if first == 'Ã' && second == '\u00a0' then true // `à`, `às`, `àquela`
    else (isLetter(after) && !isQuoteMark) || (first == 'Ã' && wordEndHalves(second))

  /** The dangerous case: the capital before can belong to a correct word such as `AMANHÃ`. */
  private def isBrokenAfterCapital(around: Around, isQuoteMark: Boolean): Boolean =
    import around.*
    if isSmall(after) then !isLetter(beforeThat) && smallLetterHalves(second) // `TÃ©cnico`
    else if !isLetter(after) then
      first == 'Ã' && !isLetter(beforeThat) && wordEndHalves(second) // `SÃ³`
    else
      first == 'Ã' && (second match
        case '“' | '”' => !isQuoteMark // `VITÃ“RIA`, `COLÃ”NIA`
        case '‡' | '‘' => true // `COMEÃ‡A`, `ESPAÃ‘A`
        case '•'       => after == 'E' // `CAMPEÃ•ES`
        case _         => false)

  /** Where the text has quote marks that cannot be the half of a broken letter. */
  private final case class Quotes(firstOpening: Int, lastClosing: Int):
    def isMark(char: Char, index: Int): Boolean =
      (char == '”' && firstOpening >= 0 && firstOpening < index) ||
        (char == '“' && lastClosing > index)

  private object Quotes:
    def of(text: String): Quotes =
      def isFree(index: Int) = index == 0 || text.charAt(index - 1) != 'Ã'
      Quotes(
        firstOpening = text.indices.indexWhere(i => text.charAt(i) == '“' && isFree(i)),
        lastClosing = text.indices.lastIndexWhere(i => text.charAt(i) == '”' && isFree(i))
      )

  private def isNeverAfterLetter(char: Char): Boolean =
    neverAfterLetter(char) || isStrayControl(char)

  /** U+0085 is also a line end, so it proves nothing. */
  private def isStrayControl(char: Char): Boolean =
    char >= 0x80 && char <= 0x9f && char != 0x85

  /** The real character at `index`, also when it is broken itself, as in `SÃ³Â\u00a0um`. */
  private def charAt(text: String, index: Int): Char =
    if index >= text.length then ' '
    else sequenceAt(text, index).fold(text.charAt(index))(_.char.toChar)

  private def charBefore(out: StringBuilder, distance: Int): Char =
    if out.length < distance then ' ' else out.charAt(out.length - distance)

  /** Not `ª` and `º`, which Unicode also calls letters. */
  private def isLetter(char: Char): Boolean = char.isLetter && char != 'ª' && char != 'º'

  private def isSmall(char: Char): Boolean = isLetter(char) && char.isLower
