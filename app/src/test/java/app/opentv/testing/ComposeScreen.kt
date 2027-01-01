/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.testing

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.children
import app.opentv.R
import java.time.Duration
import org.junit.rules.ExternalResource
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock

/** An empty activity to put a real screen in, for a Robolectric test. */
class ComposeScreen : ExternalResource() {

    private lateinit var controller: ActivityController<ComponentActivity>

    val activity: ComponentActivity get() = controller.get()

    override fun before() {
        startComposeAfresh()
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    }

    /**
     * Compose draws through one dispatcher for the whole process. Robolectric throws away what is
     * still waiting on the main thread after a test, and a dispatcher that loses its turn that way
     * never asks for another: no screen in a later test would do anything. So nothing is left waiting.
     */
    override fun after() {
        controller.close()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }

    /** Shows [content] and lets it finish what it does on opening. */
    fun show(content: @Composable () -> Unit) {
        activity.setContent(content = content)
        settle()
    }

    /**
     * Lets the screen finish what it is doing. Compose gives what has come in since the first frame
     * its place while drawing, and nothing is drawn here, so that is asked for.
     *
     * The clock is moved on by hand. Asked to idle, the looper goes on for as long as something turns on
     * screen, and before the database has answered, half a minute has gone by on that clock.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    fun settle() = repeat(3) {
        val looper = shadowOf(Looper.getMainLooper())
        val until = SystemClock.uptimeMillis() + 100
        while (looper.nextScheduledTaskTime.toMillis() in 1..until) looper.runOneTask()
        ShadowSystemClock.advanceBy(Duration.ofMillis((until - SystemClock.uptimeMillis()).coerceAtLeast(0)))
        for (window in listOfNotNull(activity.window.decorView, dialog())) {
            window.takeIf { it.isAttachedToWindow }?.let(::root)?.measureAndLayoutForTest()
        }
    }

    /** Waits for something that comes from the database, a server or real time: at most [seconds], [what] in words. */
    fun until(what: String, seconds: Int = 15, met: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!met()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Waited in vain: $what. On screen: ${texts()}")
            settle()
            Thread.sleep(5)
        }
    }

    /** The words on screen, from top to bottom, without what is out of sight. With a dialog open, those in it. */
    fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    /** What stands in the boxes for typing something in. */
    fun written(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

    /** Whether the cursor is in one of them, which brings up a phone's keyboard. */
    fun isTyping(): Boolean =
        nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true && SemanticsProperties.EditableText in it.config }

    /** Of the words on screen, those that don't fit where they stand. Only with real letters (GraphicsMode.NATIVE). */
    fun cutOff(): List<String> = nodes().filter { node ->
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        layouts.any { layout ->
            layout.didOverflowHeight || (0 until layout.lineCount).any {
                layout.isLineEllipsized(it) || layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 1
            }
        }
    }.map { node -> node.config[SemanticsProperties.Text].joinToString { it.text } }

    /** Where the first thing on screen that says [text] is. */
    fun bounds(text: String): Rect = saying(text).boundsInWindow

    /** Where the words [text] themselves are. In a row that can be pressed, [bounds] is where the whole row is. */
    fun wordsAt(text: String): Rect = nodes(together = false)
        .first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }.boundsInWindow

    /** Where the first thing is that a screen reader calls [name]. */
    fun boundsOf(name: String): Rect =
        nodes().first { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.boundsInWindow

    /** How far the bar on the card that says [text] has got, from 0 to 1. Null if it has no bar. */
    fun progress(text: String): Float? {
        val card = bounds(text)
        return nodes().filter { card.overlaps(it.boundsInWindow) }
            .firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current }
    }

    /** Whether the box that says [text] is ticked, or the row has a tick beside it, as a screen reader is told. */
    fun ticked(text: String): Boolean = saying(text).config.run {
        getOrNull(SemanticsProperties.ToggleableState)?.let { it == ToggleableState.On }
            ?: (activity.getString(R.string.common_selected) in getOrNull(SemanticsProperties.ContentDescription).orEmpty())
    }

    private fun saying(text: String): SemanticsNode =
        nodes().first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }

    /**
     * Presses the first thing on screen that says [text], or else the first that a screen reader calls so:
     * on a phone, some of a player's buttons only have their word while the focus is on them.
     */
    fun press(text: String) {
        val buttons = nodes().filter { SemanticsActions.OnClick in it.config }
        val node = buttons.firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
            ?: buttons.first { text in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        node.config[SemanticsActions.OnClick].action!!.invoke()
        settle()
    }

    /** The words on what a remote is on, or what a screen reader calls it. In touch mode, buttons don't take the highlight. */
    fun highlighted(): List<String> = nodes().map { it.config }.filter { it.getOrNull(SemanticsProperties.Focused) == true }.flatMap { config ->
        config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    /** Whether a remote is on anything at all. A text box has no words of its own for [highlighted]. */
    fun hasHighlight(): Boolean = nodes().any { it.config.getOrNull(SemanticsProperties.Focused) == true }

    /** Whether the button that says [text] can be pressed. */
    fun enabled(text: String): Boolean = SemanticsProperties.Disabled !in saying(text).config

    /** Types [text] where the cursor is, in the first [box] on screen that is open for typing, or a later one. */
    fun type(text: String, box: Int = 0) {
        val box = nodes().filter { SemanticsActions.InsertTextAtCursor in it.config }[box]
        box.config[SemanticsActions.InsertTextAtCursor].action!!.invoke(AnnotatedString(text))
        settle()
    }

    /** Puts [text] into the box called [label], in place of what is in it. */
    fun fill(label: String, text: String) {
        val box = nodes().first { node ->
            SemanticsActions.SetText in node.config && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        }
        box.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
        settle()
    }

    /** Whether a button called [name] is on screen, in words or as a picture that a screen reader calls so. */
    fun hasButton(name: String): Boolean = nodes().any { node ->
        SemanticsActions.OnClick in node.config && (
            name in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name }
            )
    }

    /** Touches the picture above the middle, where players have no buttons. */
    fun touchPicture() {
        val window = activity.window.decorView
        val at = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val touch = MotionEvent.obtain(at, at + 40 * action, action, window.width / 2f, window.height / 4f, 0)
            window.dispatchTouchEvent(touch)
            touch.recycle()
        }
        settle()
    }

    /** Touches the screen, or the dialog in front of it, at [from] and lets go there, or drags to [to] first. */
    fun touch(from: Offset, to: Offset = from) {
        val window = dialog() ?: activity.window.decorView
        val start = SystemClock.uptimeMillis()
        val way = if (from == to) emptyList() else (1..DRAG_STEPS).map { from + (to - from) * (it / DRAG_STEPS.toFloat()) }
        fun send(action: Int, at: Offset, step: Int) {
            val touch = MotionEvent.obtain(start, start + 16L * step, action, at.x, at.y, 0)
            window.dispatchTouchEvent(touch)
            touch.recycle()
        }
        send(MotionEvent.ACTION_DOWN, from, 0)
        way.forEachIndexed { at, point -> send(MotionEvent.ACTION_MOVE, point, at + 1) }
        send(MotionEvent.ACTION_UP, to, way.size + 1)
        settle()
    }

    /** Presses a key of the remote's or the phone's. Whether anything on the screen took it. As on a device, a window in front gets it. */
    fun key(code: Int): Boolean {
        val window = (dialog() ?: activity.window.decorView) as ViewGroup
        val taken = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { action ->
            window.children.any { it.hasFocus() && it.dispatchKeyEvent(KeyEvent(action, code)) }
        }
        settle()
        return taken.any { it }
    }

    /** What is in front of the screen, if there is something. */
    private fun dialog(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

    private fun nodes(together: Boolean = true): List<SemanticsNode> {
        val root = root(dialog() ?: activity.window.decorView) ?: return emptyList()
        val window = root.semanticsOwner.rootSemanticsNode.boundsInWindow
        return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = together)
            .filter { it.boundsInWindow.run { width > 0 && height > 0 && overlaps(window) } }
            .sortedWith(compareBy({ it.boundsInWindow.top }, { it.boundsInWindow.left }))
    }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.children?.firstNotNullOfOrNull { root(it) }
}

private const val DRAG_STEPS = 10
