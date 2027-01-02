/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.test.platform.app.InstrumentationRegistry
import app.opentv.MainActivity
import app.opentv.core.AppSettings
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.time.Duration
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock

/**
 * The real app in a unit test, worked from outside: remote keys and taps go in; the words on screen,
 * and those the remote is on, come out. What it finds and what it plays is up to the test, which fills
 * the app's own database first.
 *
 * Nothing is drawn here, and it is drawing that asks for the layout, so this asks for it instead, once
 * for every frame.
 */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal class AppDriver(private val remote: Boolean, start: Intent = Intent()) : Closeable {
    private val network = ProxySelector.getDefault()
    private val activity: ActivityController<MainActivity>

    init {
        // The app asks for a newer version of itself when it starts. No test talks to another machine.
        ProxySelector.setDefault(ThisMachineOnly)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(STEP_MILLIS))
        startComposeAfresh()
        activity = Robolectric.buildActivity(MainActivity::class.java, start)
        // Out of touch mode, buttons take the focus, as they do with a remote.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(!remote)
        val opensAtOnce = start.data != null || start.extras != null || AppSettings.get(activity.get()).resumeLastChannel.value
        if (opensAtOnce) setUpWithoutFrames() else activity.setup()
        settle()
        // What Android does itself when it gives the window to somebody holding a remote.
        if (remote) roots().first().view.requestFocus()
        settle()
    }

    /** Everything that can be read, or that a screen reader would say, dialogs included. */
    val words: List<String> get() = nodes().map { it.words() }.filter { it.isNotBlank() }

    /** What the remote is on, or nothing. A dialog has the remote to itself. */
    val focused: String
        get() = nodes(rootsIn(WindowInspector.getGlobalWindowViews().last()))
            .filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.joinToString { it.words() }

    /** How much room there is for what says [what]. */
    fun size(what: String): IntSize = nodes().last { what in it.words() }.size

    /** Whether any of what says [what] is on screen, and not past the edge of it or cut away. */
    fun inSight(what: String): Boolean = nodes().any { what in it.words() && !it.boundsInRoot.isEmpty }

    /** Whether the app has closed itself. */
    val closed: Boolean get() = activity.get().isFinishing

    val titleDetailsOpened: Boolean get() = activity.get().titleDetails.isInitialized()

    fun press(vararg keys: Int, settleMillis: Long = 400) {
        for (key in keys) {
            val at = SystemClock.uptimeMillis()
            // Two events and not one object twice: a window may go away between them.
            WindowInspector.getGlobalWindowViews().last().dispatchKeyEvent(KeyEvent(at, at, KeyEvent.ACTION_DOWN, key, 0))
            WindowInspector.getGlobalWindowViews().last().dispatchKeyEvent(KeyEvent(at, at + 40, KeyEvent.ACTION_UP, key, 0))
            settle(settleMillis)
        }
    }

    /** Keeps [key] down for longer than a press, and [until] something has happened. */
    fun hold(key: Int, until: () -> Boolean = { true }) {
        val at = SystemClock.uptimeMillis()
        var window = WindowInspector.getGlobalWindowViews().last()
        fun send(action: Int, repeat: Int, flags: Int = 0) {
            window.dispatchKeyEvent(KeyEvent(at, SystemClock.uptimeMillis(), action, key, repeat, 0, 0, 0, flags))
        }
        val deadline = System.nanoTime() + PATIENCE_NANOS
        send(KeyEvent.ACTION_DOWN, repeat = 0)
        settle(500)
        var repeats = 0
        while (repeats < 6 || !until()) {
            check(System.nanoTime() < deadline) { "Held in vain. On \"$focused\", with $words on screen" }
            val front = WindowInspector.getGlobalWindowViews().last()
            if (front !== window) {
                // As Android does it: the window behind hears that the key was let go of, the one in front gets the rest.
                send(KeyEvent.ACTION_UP, repeat = 0, flags = KeyEvent.FLAG_CANCELED)
                window = front
            }
            send(KeyEvent.ACTION_DOWN, ++repeats)
            settle(60)
        }
        send(KeyEvent.ACTION_UP, repeat = 0)
        settle()
    }

    /** Presses [key] until the remote is on something that says [what]. */
    fun reach(what: String, key: Int) {
        repeat(MOST_STEPS) {
            if (what in focused) return
            press(key)
        }
        check(what in focused) { "The remote never reached \"$what\". It is on \"$focused\", with $words on screen" }
    }

    fun tap(what: String) {
        val button = nodes().lastOrNull { what in it.words() && SemanticsActions.OnClick in it.config }
        checkNotNull(button) { "Nothing to tap says \"$what\", with $words on screen" }
        button.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    /** Puts [text] into the box that says [what]. */
    fun type(what: String, text: String) {
        val box = nodes().last { what in it.words() && SemanticsActions.SetText in it.config }
        box.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
        settle()
    }

    /** Lets the app run until [met], with [what] being waited for as the complaint if that never comes. */
    fun waitFor(what: String, met: () -> Boolean) {
        val deadline = System.nanoTime() + PATIENCE_NANOS
        while (!met()) {
            check(System.nanoTime() < deadline) { "Waited in vain for $what. On \"$focused\", with $words on screen" }
            run()
        }
    }

    /** Long enough for a press to have its effect on screen, though not for a stream to start. */
    fun settle(millis: Long = 400) = repeat((millis / STEP_MILLIS).toInt()) { run() }

    /** Another app comes to the front, or the screen goes dark. */
    fun leave() {
        activity.pause().stop()
        settle()
    }

    /** The app is in front again, [with] a reminder or whatever else has brought it there. */
    fun comeBack(with: Intent? = null) {
        activity.start()
        with?.let(activity::newIntent)
        activity.resume()
        settle()
    }

    /** Another app opens something in this one while it is there. */
    fun send(intent: Intent) {
        activity.pause().newIntent(intent).resume()
        settle()
    }

    /** Android takes the app down and puts it up again as it was, for one after a change of language. */
    fun rebuild() {
        activity.recreate()
        settle()
    }

    /**
     * For a start that has a channel opened at once. The looper is run until it comes to rest here, which it
     * doesn't while something goes round on screen: the time in which a stream may start would be over before
     * anything was looked at. So no frame comes by itself meanwhile.
     */
    private fun setUpWithoutFrames() {
        ShadowChoreographer.setPaused(true)
        activity.setup()
        ShadowChoreographer.setPaused(false)
        askComposeForItsFrame()
    }

    private fun run() {
        val looper = shadowOf(Looper.getMainLooper())
        val until = SystemClock.uptimeMillis() + STEP_MILLIS
        // One thing at a time, each frame with its layout. Run in one go, whoever waits for the next few
        // frames, to see something new find its place, would have waited in vain.
        while (looper.nextScheduledTaskTime.toMillis() in 1..until) {
            looper.runOneTask()
            layOut()
        }
        // Only the clock is moved on. Asked to idle, the looper would never come back while something
        // goes round and round on screen.
        ShadowSystemClock.advanceBy(Duration.ofMillis((until - SystemClock.uptimeMillis()).coerceAtLeast(0)))
        layOut()
        // The database and the player work on threads of their own.
        Thread.sleep(2)
    }

    private fun layOut() = roots().forEach { it.measureAndLayoutForTest() }

    private fun nodes(roots: List<ViewRootForTest> = roots()): List<SemanticsNode> =
        roots.flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }

    private fun SemanticsNode.words(): String =
        (config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).distinct().joinToString(" | ")

    private fun roots(): List<ViewRootForTest> = WindowInspector.getGlobalWindowViews().flatMap(::rootsIn)

    private fun rootsIn(view: View): List<ViewRootForTest> = buildList {
        if (view is ViewRootForTest) add(view)
        if (view is ViewGroup) for (at in 0 until view.childCount) addAll(rootsIn(view.getChildAt(at)))
    }

    /**
     * What is still waiting on the main thread after a test is thrown away. The whole process draws
     * through one dispatcher, and if that loses its turn, no screen in a later test does anything. So its
     * last frame is waited for: nothing turns on a screen that has gone, and the looper comes to rest.
     */
    override fun close() {
        activity.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        ProxySelector.setDefault(network)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    /** Sends whatever isn't for this machine to a port of it where nobody listens. */
    private object ThisMachineOnly : ProxySelector() {
        override fun select(uri: URI): List<Proxy> = listOf(
            if (uri.host == "127.0.0.1") Proxy.NO_PROXY else Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 9)),
        )

        override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) = Unit
    }

    private companion object {
        const val STEP_MILLIS = 20L
        const val MOST_STEPS = 40
        const val PATIENCE_NANOS = 20_000_000_000
    }
}
