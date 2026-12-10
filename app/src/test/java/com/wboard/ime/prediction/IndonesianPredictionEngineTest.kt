package com.wboard.ime.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class IndonesianPredictionEngineTest {

    private lateinit var engine: IndonesianPredictionEngine

    @Before
    fun setUp() {
        val unigrams = """
            yang	9800
            selamat	5000
            pagi	4800
            malam	4500
            tidak	8700
            terima	4900
            kasih	4880
            saya	8600
            selalu	4200
            selesai	2700
            gue	8400
            gw	8300
            gak	8600
            mager	6900
            gabut	6850
            gpp	7650
            udah	8350
            laptop	4200
        """.trimIndent().byteInputStream()

        val bigrams = """
            selamat	pagi	950
            selamat	malam	920
            terima	kasih	990
            gue	lagi	960
            gue	mau	940
            lagi	gabut	930
            lagi	mager	910
        """.trimIndent().byteInputStream()

        val shorthands = """
            yg	yang
            tdk	tidak
        """.trimIndent().byteInputStream()

        engine = IndonesianPredictionEngine().apply {
            loadFromStreams(unigrams, bigrams, shorthands)
        }
    }

    @Test
    fun prefixCompletion_ordersByFrequencyAndPreservesCase() {
        val res = engine.suggest("Sel", previousWord = null)
        assertEquals(3, res.suggestions.size)
        assertEquals("Selamat", res.suggestions[0].text)
        assertEquals("Selalu", res.suggestions[1].text)
        assertEquals("Selesai", res.suggestions[2].text)
        assertNull(res.autoCommitCandidate)
    }

    @Test
    fun nextWordBigram_predictsIndonesianFollowUp() {
        val res = engine.suggest("", previousWord = "selamat")
        assertTrue(res.suggestions.isNotEmpty())
        assertEquals("pagi", res.suggestions[0].text)
        assertEquals("malam", res.suggestions[1].text)
    }

    @Test
    fun shorthandExpansion_suggestsFullWordAndKeepsVerbatim() {
        val res = engine.suggest("yg", previousWord = null, enableShorthand = true, enableAutocorrect = true)
        assertEquals("yang", res.suggestions[0].text)
        assertEquals("yg", res.suggestions[1].text)
        assertEquals("yang", res.autoCommitCandidate)
    }

    @Test
    fun fuzzyTypoCorrection_fixesAdjacentAndTransposedTypos() {
        val res = engine.suggest("selmat", previousWord = null, enableAutocorrect = true)
        assertNotNull(res.autoCommitCandidate)
        assertEquals("selamat", res.autoCommitCandidate)
        assertEquals("selamat", res.suggestions[0].text)
    }

    @Test
    fun allCapsInput_preservesUpperCase() {
        val res = engine.suggest("TER", previousWord = null)
        assertEquals("TERIMA", res.suggestions[0].text)
    }

    @Test
    fun informalAndGaulWords_areNotOverwrittenAndPredictNextWord() {
        val gaulWord = engine.suggest("gw", previousWord = null, enableShorthand = true, enableAutocorrect = true)
        assertNull(gaulWord.autoCommitCandidate)
        assertEquals("gw", gaulWord.suggestions[0].text)

        val gaulPrefix = engine.suggest("mag", previousWord = null)
        assertEquals("mager", gaulPrefix.suggestions[0].text)

        val gaulNext = engine.suggest("", previousWord = "gue")
        assertEquals("lagi", gaulNext.suggestions[0].text)
        assertEquals("mau", gaulNext.suggestions[1].text)
    }

    @Test
    fun dynamicCliticCompletion_suggestsNyaAndKu() {
        val res = engine.suggest("laptopn", previousWord = null)
        assertTrue(res.suggestions.any { it.text == "laptopnya" })
    }

    @Test
    fun bigramContextBoostsPrefixCompletion() {
        val mini = IndonesianPredictionEngine().apply {
            loadFromStreams(
                """
                kamu	9000
                kalau	8000
                kata	7000
                kasih	4000
                terima	9000
                """.trimIndent().byteInputStream(),
                "terima	kasih	900\n".byteInputStream(),
                "".byteInputStream()
            )
        }
        // Without context the most frequent ka-word wins...
        assertEquals("kamu", mini.suggest("ka", previousWord = null).suggestions[0].text)
        // ...but after "terima" the bigram follower "kasih" is boosted first.
        val withContext = mini.suggest("ka", previousWord = "terima")
        assertEquals("kasih", withContext.suggestions[0].text)
    }

    @Test
    fun nextWord_normalizesShorthandAndCliticPreviousWord() {
        val mini = IndonesianPredictionEngine().apply {
            loadFromStreams(
                """
                yang	9000
                sekarang	8000
                sekali	7000
                rumah	8000
                besar	9000
                baru	8500
                """.trimIndent().byteInputStream(),
                """
                yang	sekarang	900
                yang	sekali	800
                rumah	besar	900
                rumah	baru	800
                """.trimIndent().byteInputStream(),
                "yg	yang\n".byteInputStream()
            )
        }
        // "yg" expands to "yang" before bigram lookup.
        val afterShorthand = mini.suggest("", previousWord = "yg")
        assertEquals("sekarang", afterShorthand.suggestions[0].text)
        assertEquals("sekali", afterShorthand.suggestions[1].text)
        // "rumahnya" strips the -nya clitic to its stem "rumah".
        val afterClitic = mini.suggest("", previousWord = "rumahnya")
        assertEquals("besar", afterClitic.suggestions[0].text)
    }

    @Test
    fun fuzzy_longWordTwoEdits_suggestsButDoesNotAutoCommit() {
        val mini = IndonesianPredictionEngine().apply {
            loadFromStreams(
                """
                pembangunan	9000
                rumah	8000
                sekali	7000
                """.trimIndent().byteInputStream(),
                "".byteInputStream(),
                "".byteInputStream()
            )
        }
        // "pembngunn" is two insertions away from "pembangunan".
        val res = mini.suggest("pembngunn", previousWord = null, enableAutocorrect = true)
        assertTrue(res.suggestions.any { it.text == "pembangunan" })
        assertNull(res.autoCommitCandidate)
    }

    @Test
    fun unknownWord_verbatimChipKeepsTypedText() {
        // Autocorrect disabled (e.g. search field): an unknown word still
        // gets a verbatim chip and is never auto-committed to a correction.
        val searchRes = engine.suggest(
            "sneakers", previousWord = null, enableAutocorrect = false
        )
        assertNull(searchRes.autoCommitCandidate)
        assertTrue(
            searchRes.suggestions.any { it.text == "sneakers" && it.isVerbatim }
        )

        // Gibberish far from every dictionary word also surfaces verbatim.
        val gibberish = engine.suggest("zxqw", previousWord = null, enableAutocorrect = true)
        assertNull(gibberish.autoCommitCandidate)
        assertTrue(gibberish.suggestions.any { it.text == "zxqw" && it.isVerbatim })
    }

    @Test
    fun bundledFullIndonesianCorpus_loadsAndPredictsFormalGaulAndShorthands() {
        val dictDir = listOf(
            File("src/main/assets/dict"),
            File("app/src/main/assets/dict")
        ).firstOrNull { it.isDirectory }
        assertNotNull(dictDir)

        val fullEngine = IndonesianPredictionEngine()
        File(dictDir, "id_unigrams.tsv").inputStream().use { u ->
            File(dictDir, "id_bigrams.tsv").inputStream().use { b ->
                File(dictDir, "id_shorthands.tsv").inputStream().use { s ->
                    fullEngine.loadFromStreams(u, b, s)
                }
            }
        }
        assertTrue(fullEngine.isLoaded)

        // Formal KBBI word coverage
        assertEquals("abdikasi", fullEngine.suggest("abdika", null).suggestions.first().text)
        // Single-letter Best-First Top-K returns high-frequency Indonesian words
        val singleM = fullEngine.suggest("m", null).suggestions.map { it.text }
        assertTrue(singleM.contains("mau") || singleM.contains("mereka") || singleM.contains("masih"))
        // Gaul & abbreviations
        assertEquals("santuy", fullEngine.suggest("santu", null).suggestions.first().text)
        assertEquals("alhamdulillah", fullEngine.suggest("alhmdlh", null).autoCommitCandidate)
        assertEquals("yang", fullEngine.suggest("yg", null).autoCommitCandidate)
        assertEquals("nggak", fullEngine.suggest("gk", null).autoCommitCandidate)
        // Expanded bigram corpus: "sudah" + "sampai" is the top follower.
        assertEquals("sampai", fullEngine.suggest("", "sudah").suggestions.first().text)
    }
}
