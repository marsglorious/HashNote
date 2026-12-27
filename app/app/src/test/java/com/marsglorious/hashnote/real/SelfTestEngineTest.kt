package com.marsglorious.hashnote.real

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.hashnote.App
import com.marsglorious.hashnote.selftest.SelfTestRunner
import com.marsglorious.hashnote.selftest.SelfTestSandbox
import com.marsglorious.hashnote.selftest.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

/**
 * Runs the phone self-test suite on the JVM, small (10 and 40 notes, no screens), to prove the
 * engine itself works before it ships: every check passes, no case is still marked as a known bug once fixed,
 * the sandbox is deleted afterwards, and a "real notes" folder next to it is never touched.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelfTestEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }

    @Before fun setUp() { Dispatchers.setMain(mainThread.asCoroutineDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain(); mainThread.shutdownNow() }

    @Test fun fullSuiteRunsSmall_andCleansUp() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val base = tmp.newFolder("private-files")
        val realNotes = tmp.newFolder("RealNotes").apply { File(this, "Mine.md").writeText("do not touch") }
        val runner = SelfTestRunner(
            ctx, ctx as App, sizes = listOf(10, 40), ui = null,
            sandboxFactory = { SelfTestSandbox.create(base, listOf(base), listOf(realNotes)) },
            quietMs = 150,
        )
        val report = runner.run()
        val text = report.toText()
        println(text)

        val failed = report.results.filter { it.status == Status.FAIL }
        assertTrue("unexpected failures:\n" + failed.joinToString("\n") { "${it.name}: ${it.detail}" }, failed.isEmpty())
        assertEquals("a known bug no longer happens: remove its marker\n$text", 0, report.count(Status.KNOWN_BUG_NOT_SEEN))
        assertTrue(text.contains("RESULT:"))
        assertTrue(text.contains("cold start"))
        assertEquals("sandbox removed", 0, base.listFiles()!!.count { it.name.startsWith("hashnote-selftest-") })
        assertEquals("do not touch", File(realNotes, "Mine.md").readText())
        assertEquals(listOf("Mine.md"), realNotes.list()!!.toList())
        assertFalse(report.cleanup.contains("COULD NOT"))
    }

    @Test fun refusesToRunWhenTheSandboxWouldBeTheRealNotes() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val realNotes = tmp.newFolder("RealNotes").apply { File(this, "Mine.md").writeText("do not touch") }
        val runner = SelfTestRunner(ctx, ctx as App, sizes = listOf(10),
            sandboxFactory = { SelfTestSandbox.create(realNotes, listOf(realNotes), listOf(realNotes)) })
        val report = runner.run()
        assertEquals(Status.FAIL, report.results.single().status)
        assertTrue(report.results.single().detail.contains("REFUSED"))
        assertEquals(listOf("Mine.md"), realNotes.list()!!.toList())
    }
}
