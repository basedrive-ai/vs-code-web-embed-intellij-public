package dev.vscodeembed.browser

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.platform.backend.observation.Observation
import com.intellij.ui.jcef.JBCefApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.cef.CefApp
import java.lang.management.ManagementFactory

/**
 * Picks the moment at which Chromium is loaded into the IDE's process (in-process mode on a Mac; see [applies]).
 *
 * Why the moment matters: Chromium's library replaces the process's memory allocator when it is loaded, and for a
 * few microseconds the original allocator isn't registered. If another thread frees memory just then, Chromium finds
 * no owner for it and stops the process: the IDE crashes. Chromium's source says so
 * (`allocator_shim_override_apple_default_zone.h`: "it's possible that another thread calls free(ptr) and 'no zone
 * found' error is hit, crashing the process"). Chrome avoids it by preparing the swap in its executable, before a
 * second thread exists; the IDE's launcher doesn't. Loaded 2-3 s into the IDE's start, as the panel used to do when
 * its tool window was restored, that happened about once in eight starts (three crashes in some 25), each time in a
 * thread that was loading classes.
 *
 * It can't be ruled out from here: only made unlikely. Chromium is loaded once per run of the IDE, so the panel waits
 * for a moment when little else runs:
 * - the IDE says the project is set up ([ProjectSetup]: its start-up activities are through, files are scanned and
 *   indexed, Gradle or Maven has synced), and
 * - for [CALM_SAMPLES] samples in a row, [SAMPLE_MS] apart, the JVM loaded next to no classes and its own compilers
 *   (the JIT: not the project's build, which nothing here waits for) did next to nothing: at start-up it loads
 *   thousands of classes a second, at rest none,
 *
 * but no longer than [MAX_WAIT_MS] after the page was ready, and not at all once asked to show it now. Then Chromium
 * is started on its own ([Stage.LOADING]) and the browser is created only when it is in: creating it loads some
 * hundred classes on the UI thread, which is what two of the three crashes were doing.
 *
 * Nothing of this applies out of process (Chromium is loaded into a process of its own), on Windows and Linux (they
 * don't swap allocators this way), or when Chromium is in the IDE's process already.
 *
 * The decisions are here, without the IDE, so they can be tested; the panel feeds it ([BrowserPanel]).
 */
internal class QuietStart(wait: Boolean) {

    /** The project's state and the JVM's counters, read at one moment ([sample]). */
    data class Sample(
        /** The project is still being set up: opening, starting, scanning, indexing, syncing. */
        val starting: Boolean,
        /** Classes the JVM has loaded since it started. */
        val classesLoaded: Long,
        /** Milliseconds its compilers have worked since it started, all of their threads together. */
        val compileMs: Long,
    )

    enum class Stage {
        /** Chromium isn't in the process: waiting for a quiet moment to start it. */
        WAITING,

        /** Chromium was started and is on its way in: nothing of ours runs meanwhile. */
        LOADING,

        /** The browser can be created. */
        READY,
    }

    @Volatile
    var stage = if (wait) Stage.WAITING else Stage.READY
        private set

    /** Why Chromium was started when it was, for the log. */
    var reason = ""
        private set

    /** How long the page had been ready when Chromium was started, for the log. */
    var waitedMs = 0L
        private set

    @Volatile
    private var last: Sample? = null

    /** Samples in a row, up to the latest, since each of which little happened. */
    @Volatile
    private var calm = 0

    private var wantedSince: Long? = null
    private var loadingSince = 0L

    /** What the latest sample showed, for the log: it tells which of the limits keeps a page waiting. */
    @Volatile
    var latest = "no sample yet"
        private set

    val isQuiet: Boolean get() = calm >= CALM_SAMPLES

    /** The next sample, [SAMPLE_MS] after the one before. */
    fun add(sample: Sample) {
        val before = last
        last = sample
        if (before == null) {
            calm = 0
            latest = "first sample"
            return
        }
        val classes = sample.classesLoaded - before.classesLoaded
        val compileMs = sample.compileMs - before.compileMs
        val little = !sample.starting && classes <= MAX_CLASSES && compileMs <= MAX_COMPILE_MS
        calm = if (little) calm + 1 else 0
        latest = (if (sample.starting) "project still being set up, " else "") +
            "$classes classes loaded, compilers worked $compileMs ms since the sample before"
    }

    /** Sampling stopped for a while: what comes next isn't compared with what was. */
    fun forget() {
        last = null
        calm = 0
        latest = "no sample yet"
    }

    /**
     * Moves on if it's time. [wanted]: a page waits to be shown. [started]: Chromium has been started, by this or by
     * something else in the IDE; [loaded]: and is in. [asked]: don't wait for a quiet moment.
     *
     * Returns true when Chromium is to be started now: once, and only if nothing else started it.
     */
    fun advance(nowMs: Long, wanted: Boolean, started: Boolean, loaded: Boolean, asked: Boolean = false): Boolean {
        when (stage) {
            Stage.WAITING -> {
                if (loaded) {
                    stage = Stage.READY
                    return false
                }
                if (started) { // by another part of the IDE: only wait until it's in
                    stage = Stage.LOADING
                    loadingSince = nowMs
                    return false
                }
                if (!wanted) {
                    wantedSince = null
                    return false
                }
                val since = wantedSince ?: nowMs.also { wantedSince = it }
                reason = when {
                    asked -> "asked to show it now"
                    isQuiet -> "the IDE is quiet"
                    nowMs - since >= MAX_WAIT_MS -> "the IDE stayed busy for ${MAX_WAIT_MS / 1000} s"
                    else -> return false
                }
                waitedMs = nowMs - since
                stage = Stage.LOADING
                loadingSince = nowMs
                return true
            }
            Stage.LOADING -> if (loaded || nowMs - loadingSince >= LOAD_TIMEOUT_MS) stage = Stage.READY
            Stage.READY -> Unit
        }
        return false
    }

    companion object {
        /** Between two samples. */
        const val SAMPLE_MS = 250

        /** Between two looks at whether Chromium is in, once it was started. */
        const val LOADING_POLL_MS = 50

        /** A second of next to nothing. */
        const val CALM_SAMPLES = 4

        /** Classes loaded between two samples that still count as nothing (at start-up: a thousand and more). */
        const val MAX_CLASSES = 10L

        /**
         * The same for the compilers' time: half of one thread's. They go on for a while after the IDE has started,
         * well below what they do during it (several threads flat out), and none of the crashes was in one of them.
         */
        const val MAX_COMPILE_MS = 125L

        /** The longest the page waits for a quiet moment: an IDE that indexes for minutes shows it then. */
        const val MAX_WAIT_MS = 30_000L

        /** Chromium is in within half a second; should it never say so, the browser is created all the same. */
        const val LOAD_TIMEOUT_MS = 10_000L

        /** Whether loading Chromium now could crash the IDE: a Mac, in-process mode, and Chromium not in yet. */
        fun applies(): Boolean = SystemInfo.isMac && !InProcessMode.isOutOfProcess() && !isLoaded()

        /** Whether anything has started Chromium in this run of the IDE. */
        fun isStarted(): Boolean = JBCefApp.isStarted()

        /**
         * Whether Chromium is in the process and initialised; also true once the IDE runs it in a process of its own
         * after all, whatever the setting said: there is nothing to wait for then.
         */
        fun isLoaded(): Boolean =
            isStarted() && (CefApp.isRemoteEnabled() || CefApp.getState() == CefApp.CefAppState.INITIALIZED)

        /** Starts Chromium: its library is loaded on a thread of its own, and this returns before it is in. */
        fun start() {
            JBCefApp.getInstance()
        }

        fun sample(project: Project): Sample {
            val starting = project.isDisposed || !project.isInitialized ||
                !StartupManager.getInstance(project).postStartupActivityPassed() || DumbService.isDumb(project) ||
                project.service<ProjectSetup>().inProgress
            val compilers = ManagementFactory.getCompilationMXBean()?.takeIf { it.isCompilationTimeMonitoringSupported }
            return Sample(
                starting,
                ManagementFactory.getClassLoadingMXBean().totalLoadedClassCount,
                compilers?.totalCompilationTime ?: 0,
            )
        }
    }
}

/**
 * The IDE's own word on whether a project is still being set up: `Observation.awaitConfiguration`, which the IDE
 * itself uses to tell when a project it opened is ready to work with. It waits for everything that registered as
 * part of setting a project up: start-up activities, scanning files and indexing them (scanning doesn't show as
 * "dumb mode"), a Gradle or Maven sync, a refresh of the file system, queued updates. Not for a build of the project.
 */
@Service(Service.Level.PROJECT)
internal class ProjectSetup(private val project: Project, private val scope: CoroutineScope) {

    private var job: Job? = null

    /** From [watch] until the IDE finds nothing left that sets the project up. */
    @Volatile
    var inProgress = false
        private set

    /** Asks the IDE (again, if the last answer has come). */
    @Synchronized
    fun watch() {
        if (job?.isActive == true) return
        inProgress = true
        job = scope.launch {
            try {
                Observation.awaitConfiguration(project)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // an IDE without this API: the other signs of a quiet IDE still count
                LOG.info("Claude Code GUI: couldn't ask the IDE whether the project is set up ($e)")
            }
            inProgress = false
        }
    }

    private companion object {
        val LOG = logger<ProjectSetup>()
    }
}
