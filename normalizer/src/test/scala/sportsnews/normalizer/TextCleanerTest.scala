package sportsnews.normalizer

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}

class TextCleanerTest extends munit.FunSuite:

  private val nbsp = "\u00a0"
  private val shy = "\u00ad"

  private def value(raw: String): String = TextCleaner.clean(raw).value

  private def checkAll(name: String)(cases: (String, String)*)(using munit.Location): Unit =
    cases.foreach { (raw, expected) =>
      test(s"$name: ${raw.take(40)}")(assertEquals(value(raw), expected))
    }

  private def checkSame(name: String)(texts: String*)(using munit.Location): Unit =
    checkAll(name)(texts.map(text => text -> text)*)

  /** Breaks a text as a wrong charset does. Bytes without a character become C1 controls. */
  private def breakAsWindows1252(text: String): String =
    val shown = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008dŽ\u008f\u0090‘’“”•–—˜™š›œ\u009džŸ"
    breakAsLatin1(text).map(c => if c >= 0x80 && c <= 0x9f then shown.charAt(c - 0x80) else c)

  private def breakAsLatin1(text: String): String = String(text.getBytes(UTF_8), ISO_8859_1)

  private val correctTexts = Vector(
    "O avançado não treinou, mas está pronto para amanhã.",
    "À espera de ação: três golos às águias, à chuva, com emoção e fé",
    "Já há pré-época; o árbitro pôs fim à polémica em São João",
    "É já amanhã! Óscar, Ângelo, Íris e Úrsula vão à seleção.",
    "NÃO HÁ DÚVIDAS: CAMPEÕES SÃO OS LEÕES, DIZ A SELEÇÃO",
    "“AMANH\u00c3” é a palavra-chave, ‘AMANHÃ’ também",
    "«AMANH\u00c3»",
    "VENCER AMANHÃ… OU NUNCA",
    "AMANHÃ…TALVEZ",
    "IRMÃ – MAÇÃ — MANHÃ–TARDE—NOITE",
    "MANHÃ•TARDE•NOITE",
    "“MANH\u00c3”, “L\u00c3”, «FÃ», «SÃ» e FÃ…",
    "A letra “\u00c3”, «Ã», ‘Ã’, «Â», “\u00c3”e “É”",
    "Disse “AMANH\u00c3”DEPOIS de sair",
    "CAFÉ” e “VOCÊ… AVÓ» ROBÔ— ÇÃO",
    "“MANH\u00c3“, „MANH\u00c3“, ´MANHÃ´, ¨MANH\u00c3¨, MAÇÃ²",
    "Ele disse “sim, amanhã…” e «é já manhã»",
    "1.ª mão, 2.º lugar, 37,5°, ½ hora, 10 €, 5 £, © 2026, ™",
    "Benfica & Porto: 5 < 6 > 4, R&D, B&B, a <b e c> d, x<y",
    "Quem ganha? Ninguém sabe?! (Sério?) \"Sim?\" ganha?Talvez",
    "Željko Šimić, Łukasz, Ümit, Čech, Müller, Sørensen, Muñoz, Ødegård",
    "Aspas 'simples' \"duplas\" ‹fr› `x` - – —",
    "Golo ⚽️ 👩🏽‍🦰 ❤️‍🔥 1️⃣ 🇵🇹 👍🏿",
    "Â Ã Ç Õ É Ê Í Ó Ô Ú À Á ã â ç õ"
  )

  correctTexts.foreach { text =>
    test(s"correct text stays the same, without a warning: $text") {
      assertEquals(TextCleaner.clean(text), CleanText(text, Set.empty))
    }
  }

  test("a capital word that ends in Ã stays the same before every closing mark") {
    for
      word <- Vector("AMANHÃ", "A IRMÃ", "LÃ", "disse a FÃ")
      mark <- "”’“‘…–—»«›‹•·™®°²¹´¨†‡?!,.;:)"
      after <- Vector("", " ", " e ", ", ", " NÃO", ".")
    do
      val text = s"$word$mark${after}x".dropRight(1).trim
      assertEquals(TextCleaner.clean(text), CleanText(text, Set.empty))
  }

  test("cleaning a cleaned text changes nothing") {
    val raw =
      Vector("&amp;atilde; <b>JosÃ©</b>", "â€œSÃ³â€\u009d&nbsp; Jo?o", "a\u200b\u0303 &lt; b")
    (correctTexts ++ raw).foreach { text =>
      val once = TextCleaner.clean(text)
      assertEquals(TextCleaner.clean(once.value), once)
    }
  }

  test("HTML spaces after a capital word are spaces, not half a letter") {
    assertEquals(value(s"IRMÃ${nbsp}DO CAMPEÃO, MAÇÃ${nbsp}"), "IRMÃ DO CAMPEÃO, MAÇÃ")
    assertEquals(value("LÃ&nbsp;de ovelha"), "LÃ de ovelha")
    assertEquals(value(s"IRMÃ${shy}ZINHA NA CÂ${shy}MARA"), "IRMÃZINHA NA CÂMARA")
    assertEquals(value("AMANHÃ\u0085NUNCA"), "AMANHÃ NUNCA")
  }

  // 1. HTML codes

  checkAll("HTML codes")(
    "sele&ccedil;&atilde;o" -> "seleção",
    "Jos&#233; e S&#xE3;o Jo&#XE3;o" -> "José e São João",
    "amanh&amp;atilde; &amp;#225;gua" -> "amanhã água",
    "Benfica &amp; Porto" -> "Benfica & Porto",
    "&amp;amp;amp;" -> "&amp;",
    "5 &lt; 6" -> "5 < 6",
    "&ldquo;Sim&rdquo; &#147;n&atilde;o&#148; &hellip;" -> "“Sim” “não” …",
    "um&nbsp;&nbsp;golo" -> "um golo",
    "Jos&eacute vai, S&#227o" -> "José vai, São",
    "&notavel; &desconhecido; & &; &# &#x; &#xZZ;" -> "&notavel; &desconhecido; & &; &# &#x; &#xZZ;",
    "vitória&notícia ?a=1&copy=2" -> "vitória&notícia ?a=1&copy=2",
    "custa $5 \\1 &euro;" -> "custa $5 \\1 €",
    "a&#1;b&#x7f;c&#8203;d&shy;e" -> "abcde",
    "Jos&#195;&#169;" -> "José"
  )

  test("a code for a character that cannot exist is a lost character") {
    Vector("&#0;", "&#xFFFD;", "&#55357;", "&#xD83D;", "&#99999999999999;", "&#x110000;").foreach {
      code =>
        assertEquals(
          TextCleaner.clean(s"Jo${code}o"),
          CleanText("Jo�o", Set(Warning.LostCharacters))
        )
    }
  }

  // 2. Tags

  checkAll("tags")(
    "<b>Golo</b> do <EM>Porto</EM>" -> "Golo do Porto",
    "<strong class=\"x y\">So</strong>rte" -> "Sorte",
    "um<br>dois<br/>três<BR />quatro" -> "um dois três quatro",
    "<span style='color:red' data-x=\"1\">não</span>" -> "não",
    "<a href=\"https://example.com/?a=1\">aqui</a>" -> "aqui",
    "&lt;i&gt;já&lt;/i&gt;" -> "já",
    "&amp;lt;b&amp;gt;já" -> "já",
    "<script>x</script> <bola> <3 <b" -> "<script>x</script> <bola> <3 <b"
  )

  // 3. Mojibake

  checkAll("mojibake")(
    "JosÃ©" -> "José",
    "nÃ£o" -> "não",
    "â€œSimâ€\u009d â€“ disse â€˜eleâ€™â€¦" -> "“Sim” – disse ‘ele’…",
    s"Ã$nbsp tarde, Ã${nbsp}s 20h, Ã${nbsp}quela hora" -> "à tarde, às 20h, àquela hora",
    s"Ã$nbsp" -> "à",
    s"Ã$nbsp noite, Ã${nbsp}noite, Ã${nbsp}sombra (Ã${nbsp}Luz)" -> "à noite, à noite, à sombra (à Luz)",
    "Ã\u0081gua, Ã\u008dris" -> "Água, Íris",
    "SÃ³, SÃ©, VÃª, HÃ¡, JÃ¡ Ã©" -> "Só, Sé, Vê, Há, Já é",
    s"SÃ³Â${nbsp}um" -> "Só um",
    s"TÃ©cnico, LÃ${shy}der, TÃ´nico" -> "Técnico, Líder, Tônico",
    "Ã‰ Ã“scar e Ã‚ngelo" -> "É Óscar e Ângelo",
    "NÃƒO, SELEÃ‡ÃƒO, CAMPEÃ•ES" -> "NÃO, SELEÇÃO, CAMPEÕES",
    "VITÃ“RIA NA COLÃ”NIA" -> "VITÓRIA NA COLÔNIA",
    s"1.Âª mÃ£o, 2.Âº, Â«simÂ», BENFICAÂ${nbsp}VENCE" -> "1.ª mão, 2.º, «sim», BENFICA VENCE",
    "10 â‚¬ â„¢" -> "10 € ™",
    "ModriÄ‡, Å½eljko, Å ibenik".replace("Å ", s"Å$nbsp") -> "Modrić, Željko, Šibenik",
    "golo ðŸ”¥ âš½" -> "golo 🔥 ⚽",
    "ï»¿Golo" -> "Golo"
  )

  test("common words are repaired from windows-1252, from latin-1, and when broken twice") {
    val words = Vector(
      "José não está à espera: é já às três, só há ação",
      "Époça de emoções – “sim”, disse… ‘talvez’ — 1.º e 2.ª",
      "NÃO HÁ VITÓRIA, SELEÇÃO E LEÕES EM ÉPOCA DE INÍCIO. VOCÊS",
      "Órgão, Índio, Última, Âmbito, À vontade, Água, Côte, pôs, avô",
      "Pinguim, qüen, «aspas», 10 €, 37°, Müller, Muñoz, Modrić, Sørensen"
    )
    words.foreach { text =>
      assertEquals(value(breakAsWindows1252(text)), text)
      assertEquals(value(breakAsLatin1(text)), text)
      assertEquals(value(breakAsWindows1252(breakAsWindows1252(text))), text)
      assertEquals(value(breakAsLatin1(breakAsLatin1(text))), text)
    }
  }

  test("emoji are repaired from windows-1252 and from latin-1") {
    assertEquals(value(breakAsWindows1252("Golo ⚽ 🔥")), "Golo ⚽ 🔥")
    assertEquals(value(breakAsLatin1("Golo ⚽ 🔥")), "Golo ⚽ 🔥")
  }

  checkAll("a broken word does not change the correct words next to it")(
    "“AMANH\u00c3” joga o JosÃ©" -> "“AMANH\u00c3” joga o José",
    "JosÃ© volta AMANHÃ… ou «AMANH\u00c3»" -> "José volta AMANHÃ… ou «AMANH\u00c3»",
    "A IRMÃ – nÃ£o a MÃE – é FÃ" -> "A IRMÃ – não a MÃE – é FÃ",
    s"MAÇÃ${nbsp}e pÃ£o" -> "MAÇÃ e pão"
  )

  checkSame("not reversible or in doubt, so it stays")(
    "AVÃ“ e METRÃ”",
    "Ãgua",
    "â€ sim",
    "manhã…” á…» â…”",
    "JosÃ"
  )

  // 4. Accents

  checkAll("accents")(
    "ama\u0303o na\u0303o, voce\u0302, c\u0327a, A\u0301gua" -> "amão não, você, ça, Água",
    "na\u200b\u0303o" -> "não",
    "2.º 1.ª ½ … ﬁ ²" -> "2.º 1.ª ½ … ﬁ ²"
  )

  // 5. Hidden characters

  checkAll("hidden characters")(
    s"fute${shy}bol" -> "futebol",
    "\ufeffgo\u200blo\u200c \u2060do\u200d dia\u200e" -> "golo do dia",
    "\u202egolo\u202c \u2066x\u2069" -> "golo x",
    "go\u0000l\u0007o\u009f\u001b" -> "golo",
    "go\ufe0flo\uffff" -> "golo",
    "⚽\u200d e 1\ufe0f" -> "⚽ e 1"
  )

  test("the flag of England stays, other hidden letters after a flag do not") {
    def hidden(text: String) = text.map(c => Character.toString(0xe0000 + c)).mkString
    val england = "🏴" + hidden("gbeng") + Character.toString(0xe007f)
    assertEquals(value(s"$england golo"), s"$england golo")
    assertEquals(value("🏴" + hidden("segredo") + " golo"), "🏴 golo")
  }

  test("a lone surrogate is a lost character") {
    Vector("Jo\ud83do", "Jo\ude00o").foreach { raw =>
      assertEquals(TextCleaner.clean(raw), CleanText("Jo�o", Set(Warning.LostCharacters)))
    }
  }

  // 6. Spaces

  checkAll("spaces")(
    "" -> "",
    " \t\r\n\u00a0\u2003\u3000\u2028 " -> "",
    "\u200b \ufeff" -> "",
    s"  um\r\n\tdois$nbsp\u2009 três\u2029quatro\u0085cinco\u000bseis " ->
      "um dois três quatro cinco seis",
    "um \u200b dois" -> "um dois"
  )

  // 7. Lost letters

  test("a lost letter stays and gives a warning") {
    Vector("Jo?o", "N?O", "S?o", "Jo�o", "� golo", "sele??o e n?o").foreach { text =>
      assertEquals(TextCleaner.clean(text), CleanText(text, Set(Warning.LostCharacters)))
    }
    assertEquals(
      TextCleaner.clean("Joï¿½o"),
      CleanText("Jo�o", Set(Warning.LostCharacters))
    )
  }

  test("a question mark in a web address is not a lost letter") {
    Vector(
      "https://youtube.com/watch?v=abc",
      "Veja (http://example.test/a?b=c&d=e?f) já",
      "vídeo:https://example.test/?q=a",
      "www.example.test?id=a",
      "em example.test/jogo?id=a."
    ).foreach(text => assertEquals(TextCleaner.clean(text), CleanText(text, Set.empty)))
  }

  test("a lost letter next to a web address still gives a warning") {
    Vector(
      "https://example.test/watch?v=abc Jo?o",
      "Jo?o:https://example.test",
      "fim.N?o foi",
      "Jo?o/Rui",
      "https://example.test/\uFFFD"
    ).foreach { text =>
      assertEquals(TextCleaner.clean(text), CleanText(text, Set(Warning.LostCharacters)))
    }
  }

  // Large input

  test("one million characters finish quickly") {
    val size = 1_000_000
    val pieces = Vector(
      "a",
      " ",
      "&",
      "&amp;",
      "&a",
      "&#1",
      "<",
      "<b ",
      "<b>",
      "<b a=",
      "Ã",
      "ÃƒÂ",
      "â€œ",
      "“Ã”A",
      "?",
      "a?",
      "\u200b",
      "\ud83d",
      "⚽\u200d",
      "🏴",
      "\u0301",
      "\u0301\u0316",
      "não é ",
      "a?b",
      "a?b ",
      "a.b/?c ",
      "a.",
      s"Ã${nbsp}a"
    )
    val inputs = pieces.map(piece => piece.repeat(size / piece.length)) ++
      Vector("&" + "a" * size, "&#" + "9" * size, "<b " + " " * size, "<b a=" + "x" * size)
    inputs.foreach { raw =>
      val start = System.nanoTime()
      val _ = TextCleaner.clean(raw)
      val seconds = (System.nanoTime() - start) / 1e9
      assert(seconds < 10, s"${raw.take(8)} took $seconds s")
    }
  }
