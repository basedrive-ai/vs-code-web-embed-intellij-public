package dev.vscodeembed.browser

import dev.vscodeembed.browser.QuietStart.Sample
import dev.vscodeembed.browser.QuietStart.Stage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QuietStartTest {

    /** An IDE at rest: nothing loaded or compiled between samples. */
    private fun QuietStart.rest(samples: Int, classes: Long = 100_000, compileMs: Long = 50_000) =
        repeat(samples) { add(Sample(starting = false, classes, compileMs)) }

    private fun QuietStart.waiting(nowMs: Long, asked: Boolean = false) =
        advance(nowMs, wanted = true, started = false, loaded = false, asked = asked)

    @Test
    fun `where loading Chromium is safe, the browser can be created at once`() {
        val start = QuietStart(wait = false)
        assertEquals(Stage.READY, start.stage)
        assertFalse(start.advance(0, wanted = true, started = false, loaded = false))
        assertEquals(Stage.READY, start.stage)
    }

    @Test
    fun `quiet takes a second of next to nothing, counted from the second sample`() {
        val start = QuietStart(wait = true)
        start.rest(QuietStart.CALM_SAMPLES) // the first sample has nothing to compare with
        assertFalse(start.isQuiet)
        start.rest(1)
        assertTrue(start.isQuiet)
    }

    @Test
    fun `an IDE that is starting is not quiet - classes pour in, the compilers work, the project indexes`() {
        val start = QuietStart(wait = true)
        var classes = 20_000L
        repeat(20) { start.add(Sample(starting = false, classes, 0)); classes += 1_500 }
        assertFalse(start.isQuiet, "loading classes")

        var compileMs = 0L
        repeat(20) { start.add(Sample(starting = false, classes, compileMs)); compileMs += 400 }
        assertFalse(start.isQuiet, "compiling")

        repeat(20) { start.add(Sample(starting = true, classes, compileMs)) }
        assertFalse(start.isQuiet, "still being set up, though nothing is loaded or compiled")

        start.rest(QuietStart.CALM_SAMPLES, classes, compileMs)
        assertTrue(start.isQuiet, "at rest at last")
    }

    @Test
    fun `a little is still quiet - a burst is not, and the count starts over`() {
        val start = QuietStart(wait = true)
        var classes = 100_000L
        var compileMs = 50_000L
        fun next(moreClasses: Long, moreMs: Long) {
            classes += moreClasses
            compileMs += moreMs
            start.add(Sample(starting = false, classes, compileMs))
        }
        next(0, 0)
        repeat(QuietStart.CALM_SAMPLES) { next(QuietStart.MAX_CLASSES, QuietStart.MAX_COMPILE_MS) }
        assertTrue(start.isQuiet)

        next(QuietStart.MAX_CLASSES + 1, 0)
        assertFalse(start.isQuiet)
        repeat(QuietStart.CALM_SAMPLES - 1) { next(0, 0) }
        assertFalse(start.isQuiet)
        next(0, 0)
        assertTrue(start.isQuiet)

        next(0, QuietStart.MAX_COMPILE_MS + 1)
        assertFalse(start.isQuiet)
    }

    @Test
    fun `Chromium is started once, when a page waits and the IDE is quiet - the browser comes when it is in`() {
        val start = QuietStart(wait = true)
        start.rest(QuietStart.CALM_SAMPLES + 1)
        assertFalse(start.advance(0, wanted = false, started = false, loaded = false), "no page waits: nothing to load it for")
        assertEquals(Stage.WAITING, start.stage)

        assertTrue(start.waiting(1_000))
        assertEquals(Stage.LOADING, start.stage)
        assertEquals("the IDE is quiet", start.reason)
        assertEquals(0, start.waitedMs)

        assertFalse(start.advance(1_050, wanted = true, started = true, loaded = false), "started once only")
        assertEquals(Stage.LOADING, start.stage)
        assertFalse(start.advance(1_100, wanted = true, started = true, loaded = true))
        assertEquals(Stage.READY, start.stage)
    }

    @Test
    fun `a busy IDE gets the page after the longest wait, counted from when the page was ready`() {
        val start = QuietStart(wait = true)
        assertFalse(start.waiting(50_000)) // the IDE had been up for a while: that doesn't count
        assertFalse(start.waiting(50_000 + QuietStart.MAX_WAIT_MS - 1))
        assertEquals(Stage.WAITING, start.stage)
        assertTrue(start.waiting(50_000 + QuietStart.MAX_WAIT_MS))
        assertEquals(Stage.LOADING, start.stage)
        assertEquals(QuietStart.MAX_WAIT_MS, start.waitedMs)
        assertTrue("busy" in start.reason, start.reason)
    }

    @Test
    fun `the wait starts over when the page went away meanwhile`() {
        val start = QuietStart(wait = true)
        assertFalse(start.waiting(0))
        assertFalse(start.advance(10_000, wanted = false, started = false, loaded = false)) // a checklist shows instead
        assertFalse(start.waiting(QuietStart.MAX_WAIT_MS))
        assertTrue(start.waiting(2 * QuietStart.MAX_WAIT_MS))
    }

    @Test
    fun `Show Now does not wait`() {
        val start = QuietStart(wait = true)
        assertFalse(start.waiting(0))
        assertTrue(start.waiting(700, asked = true))
        assertEquals(Stage.LOADING, start.stage)
        assertEquals(700, start.waitedMs)
        assertFalse(start.waiting(800, asked = true), "asked twice: started once")
    }

    @Test
    fun `when something else in the IDE starts Chromium, the panel does not, and waits until it is in`() {
        val start = QuietStart(wait = true)
        start.rest(QuietStart.CALM_SAMPLES + 1)
        assertFalse(start.advance(0, wanted = true, started = true, loaded = false))
        assertEquals(Stage.LOADING, start.stage)
        assertFalse(start.advance(300, wanted = true, started = true, loaded = true))
        assertEquals(Stage.READY, start.stage)

        val late = QuietStart(wait = true) // found loaded at the first look
        assertFalse(late.advance(0, wanted = false, started = true, loaded = true))
        assertEquals(Stage.READY, late.stage)
    }

    @Test
    fun `should Chromium never report that it is in, the browser is created all the same`() {
        val start = QuietStart(wait = true)
        assertTrue(start.waiting(0, asked = true))
        assertFalse(start.advance(QuietStart.LOAD_TIMEOUT_MS - 1, wanted = true, started = true, loaded = false))
        assertEquals(Stage.LOADING, start.stage)
        assertFalse(start.advance(QuietStart.LOAD_TIMEOUT_MS, wanted = true, started = true, loaded = false))
        assertEquals(Stage.READY, start.stage)
    }

    @Test
    fun `the latest sample is described for the log`() {
        val start = QuietStart(wait = true)
        assertEquals("no sample yet", start.latest)
        start.add(Sample(starting = true, 1_000, 200))
        assertEquals("first sample", start.latest)
        start.add(Sample(starting = true, 2_500, 900))
        assertEquals("project still being set up, 1500 classes loaded, compilers worked 700 ms since the sample before", start.latest)
        start.add(Sample(starting = false, 2_503, 910))
        assertEquals("3 classes loaded, compilers worked 10 ms since the sample before", start.latest)
    }

    @Test
    fun `after a pause in sampling, what was is forgotten`() {
        val start = QuietStart(wait = true)
        start.rest(QuietStart.CALM_SAMPLES + 1)
        assertTrue(start.isQuiet)
        start.forget()
        assertFalse(start.isQuiet)
        start.rest(QuietStart.CALM_SAMPLES, classes = 150_000) // much was loaded during the pause: not compared
        assertFalse(start.isQuiet)
        start.rest(1, classes = 150_000)
        assertTrue(start.isQuiet)
    }
}
