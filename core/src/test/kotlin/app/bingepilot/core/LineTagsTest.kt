package app.bingepilot.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineTagsTest {
    private val several = LineTags.Tag(to = LineTags.To.Several)
    private val woman = LineTags.Tag(to = LineTags.To.Woman)
    private val terms = mapOf("slime" to "סליים")

    @Test fun hints() {
        assertEquals("They said to them: \"Are you ready?\"", TagHints.hint(several, "Are you ready?"))
        assertEquals("She said: \"I'm ready.\"", TagHints.hint(LineTags.Tag(she = true), "I'm ready."))
        // Nothing in the line about her: no hint
        assertEquals("Let's go.", TagHints.hint(LineTags.Tag(she = true), "Let's go."))
        assertEquals("אתם מוכנים?", TagHints.cut("הם אמרו להם: \"אתם מוכנים?\""))
        assertNull(TagHints.cut("אתם מוכנים?"))
        // The hint's quotes go wherever the model put them, one of them lost too; the line's own stay
        for ((out, line) in listOf("\"בואו נלך.\"." to "בואו נלך.", "בואו נלך.\"" to "בואו נלך.", "\"בואו נלך." to "בואו נלך.", "\"בואו נלך\"!" to "בואו נלך!",
            "\"למה את מתכוונת ב\"הכול\"?" to "למה את מתכוונת ב\"הכול\"?", "\"למה את מתכוונת ב\"הכול\"?\"" to "למה את מתכוונת ב\"הכול\"?",
            "\"שאלתם את ד\"ר כהן?\"" to "שאלתם את ד\"ר כהן?", "\"תגידו \"טרף\"\"." to "תגידו \"טרף\".", "\"הכול\" זה הרבה" to "\"הכול\" זה הרבה"))
            assertEquals(line, TagHints.cut("הם אמרו להם: $out"))
        assertNull(TagHints.cut("הם אמרו להם: \"\"."))
    }

    @Test fun onlyWhatTheTagIsAbout() {
        assertTrue(TagHints.better("מה שלא תעשה, אל תתרחק מהקבוצה.", "מה שלא תעשו, אל תתרחקו מהקבוצה.", several))
        assertTrue(TagHints.better("אתה צריך לעזוב אותו.", "את צריכה לעזוב אותו.", woman))
        // Only other words: the children became a girl
        assertFalse(TagHints.better("התבררה כילדים שזומנו לכאן", "התבררה כילדה שזומנה לכאן", several))
        // "אתן" is "I will give" here, still to one man
        assertFalse(TagHints.better("אני אשחרר אותך רק הפעם.", "אני אתן לך ללכת רק הפעם.", several))
        assertTrue(TagHints.better("אתה בטוח?", "אתן בטוחות?", several))
        // Half of the line is gone
        assertFalse(TagHints.better("אתה מוכן? כי אנחנו יוצאים עוד מעט ולא נחזור", "אתם מוכנים?", several))
    }

    @Test fun onlyWhatATagCanStillChange() {
        assertTrue(TagHints.open("צא.", "Get out.", woman))
        assertTrue(TagHints.open("אתה מוכן?", "Are you ready?", several))
        // Already said to a woman
        assertFalse(TagHints.open("את צריכה לעזוב אותו.", "You need to leave him.", woman))
        // About others: nothing in it depends on who hears it
        assertFalse(TagHints.open("הוא כאן.", "He is here.", woman))
        // She speaks: only where she speaks of herself
        assertTrue(TagHints.open("אני יודע.", "I know.", LineTags.Tag(she = true)))
        assertFalse(TagHints.open("אני יודעת.", "I know.", LineTags.Tag(she = true)))
        assertFalse(TagHints.open("צא.", "Get out.", LineTags.Tag(she = true)))
    }

    @Test fun terms() {
        assertEquals("You're a Dravik?", TagHints.swap("You're a slime?", terms))
        assertEquals("the Dravik that", TagHints.swap("the slimes that", terms))
        // Part of a longer name: left to the translator
        assertEquals("the Slime King came", TagHints.swap("the Slime King came", terms))
        assertEquals("אתה סליים?", TagHints.back("אתה דרוויק?", "You're a slime?", terms))
        assertNull(TagHints.back("אתה Dravik?", "You're a slime?", terms))
        assertNull(TagHints.back("אתה רפש?", "You're a slime?", terms))
        // Two of them in one line: one goes by the made-up name, and comes back as itself
        val two = mapOf("slime" to "סליים", "orc" to "אורק")
        assertEquals("The orc ate the Dravik.", TagHints.swap("The orc ate the slime.", two)); assertEquals(2, TagHints.count("The orc ate the slime.", two))
        assertEquals("the Slime King and an Dravik", TagHints.swap("the Slime King and an orc", two))
        assertEquals("מלך הרפש ואורק", TagHints.back("מלך הרפש ודרוויק", "the Slime King and an orc", two))
    }

    @Test fun termsInPlaceOfTheirMeaning() {
        val l = mapOf(TagHints.literal("הרפש.", "סליים")!! to "סליים", TagHints.literal("רפש", "סליים")!! to "סליים").filterKeys { it == "רפש" }
        assertEquals("הסליים הזה הוא חיה אמיתית...", TagHints.inPlace("הרפש הזה הוא חיה אמיתית...", l))
        assertEquals("אז באמת נולדתי מחדש כסליים...", TagHints.inPlace("אז באמת נולדתי מחדש כרפש...", l))
        assertNull(TagHints.inPlace("התגלגלתי מחדש כחלאה", l))
        // Part of another word; a feminine word, two words: not changed inside the sentence
        assertNull(TagHints.inPlace("זה משהו מרופש", l)); assertNull(TagHints.literal("חלאה", "סליים")); assertNull(TagHints.literal("חומר דביק", "סליים"))
        assertEquals("Hey, Mr. Dravik!", TagHints.swap("Hey, Mr. Slime!", terms))
        assertEquals("the Slime King came", TagHints.swap("the Slime King came", terms))
    }

    /** A being in the word's place makes it a term; an ordinary word is dropped after two mentions; rows of one length go together. */
    @Test fun findsTheShowsWords() {
        // A tokenizer of single letters, and three whole words the model may answer with
        val pieces = ('a'..'z').map { it.toString() } + listOf("\u0120", ".") + listOf("person", "metal", "xx")
        val load = { LineTags.load((listOf("${pieces.size} 0") + pieces).iterator(), emptySequence(),
            sequenceOf("person\tL", "metal\tN", "slime\tT\tסליים", "herb\tT\tהרב", "refuge\tT\tרפיוג")) }
        val wide = "a".repeat(50)
        val lines = List(4) { "$wide zz a slime zz $wide" } + List(9) { "$wide b herbs b $wide" } + List(4) { "$wide zz refugees zz $wide" }
        val rows = ArrayList<List<LongArray>>()
        val z = pieces.indexOf("z").toLong()
        val run = object : LineTags.Scorer {
            override fun tag(ids: LongArray) = error("not asked")
            override fun fits(batch: List<LongArray>) = batch.also { rows += it }.map { r ->
                listOf((if (z in r) pieces.indexOf("person") else pieces.indexOf("metal")) to 0.5f, pieces.indexOf("xx") to 0.4f) }
        }
        val steps = ArrayList<Float>()
        assertEquals(mapOf("slime" to "סליים"), load().terms(lines, emptyMap(), run, step = { steps += it }))
        assertTrue(rows.all { b -> b.size <= 8 && b.map { it.size }.distinct().size == 1 })
        assertEquals(4 + 2, rows.sumOf { it.size }) // slime 4 of 4, herb 2 of 9, "refugees" is not of "refuge"
        assertEquals(steps.sorted(), steps); assertEquals(1f, steps.last())
    }

    /** The thresholds are the model's own. */
    @Test fun aTagCountsFromItsModelsThreshold() {
        fun of(from: List<Float>) = LineTags.load(listOf("1 0", "a").iterator(), emptySequence(), emptySequence(), from)
        val s = floatArrayOf(0.88f, 0.1f, 0.73f)
        assertTrue(of(LineTags.FROM).tag(s).none)
        assertEquals(LineTags.Tag(she = true, to = LineTags.To.Several), of(listOf(0.861f, 0.81f, 0.721f)).tag(s))
    }

    /** The same ids as Python's tokenizer; data outside the repo: BPE_FIXTURE, a folder with bpe.txt and bpe_fixture.tsv. */
    @Test fun tokenizer() {
        val d = System.getenv("BPE_FIXTURE")?.let { File(it) } ?: return
        val bpe = File(d, "bpe.txt").bufferedReader().use { Bpe(it.lineSequence().iterator()) }
        val bad = File(d, "bpe_fixture.tsv").readLines().filter { l -> val (t, ids) = l.split('\t'); bpe.encode(" " + t.lowercase()).joinToString(" ") != ids }
        assertEquals(emptyList<String>(), bad.take(5))
    }
}
