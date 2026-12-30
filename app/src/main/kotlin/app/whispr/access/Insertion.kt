package app.whispr.access

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import app.whispr.refine.FieldKind
import app.whispr.refine.Joiner

/** The text of a field with [insert] put at the cursor or over the selection, and where the cursor goes. */
data class Edited(val text: String, val cursor: Int)

object Edit {
    /** [start], [end]: the selection as Android reports it: reversed, out of range or -1 if unknown. */
    fun insert(old: String, start: Int, end: Int, insert: String): Edited {
        val a = if (start < 0 || end < 0) old.length else minOf(start, end).coerceAtMost(old.length)
        val b = if (start < 0 || end < 0) old.length else maxOf(start, end).coerceAtMost(old.length)
        val fitted = Joiner.fit(insert, old.substring(0, a), old.substring(b))
        return Edited(old.substring(0, a) + fitted + old.substring(b), a + fitted.length)
    }
}

/** Ways to put text into another app's field, best first. Each returns false only if the field is as it was before. */
class Inserter(private val service: AccessibilityService) {
    suspend fun insert(node: AccessibilityNodeInfo, text: String, kind: FieldKind): Boolean {
        val clean = if (kind == FieldKind.TEXT) text else text.replace(Regex("\\s*\\n+\\s*"), " ")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && type(clean)) return true
        return replace(node, clean) || paste(node, clean)
    }

    /** As a keyboard would: works at the cursor and keeps the app's own undo and formatting. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun type(text: String): Boolean {
        val method = service.inputMethod?.takeIf { it.currentInputStarted } ?: return false
        val field = method.currentInputConnection ?: return false
        val around = field.getSurroundingText(NEAR, NEAR, 0)
        val fitted = if (around == null) text else {
            val s = around.text
            val a = minOf(around.selectionStart, around.selectionEnd).coerceIn(0, s.length)
            val b = maxOf(around.selectionStart, around.selectionEnd).coerceIn(0, s.length)
            Joiner.fit(text, s.subSequence(0, a), s.subSequence(b, s.length))
        }
        field.commitText(fitted, 1, null)
        if (around == null) return true // the app tells nothing about its text, so there is nothing to check
        val had = around.offset + around.text.length to around.text.toString()
        repeat(6) {
            kotlinx.coroutines.delay(50)
            val s = field.getSurroundingText(NEAR, NEAR, 0) ?: return true
            if (s.offset + s.text.length to s.text.toString() != had) return true
        }
        return false
    }

    private fun replace(node: AccessibilityNodeInfo, text: String): Boolean {
        if (!node.refresh() || node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return false
        val old = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val new = Edit.insert(old, node.textSelectionStart, node.textSelectionEnd, text)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, new.text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, new.cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, new.cursor)
        })
        return !node.refresh() || node.text?.toString().orEmpty() != old
    }

    private fun paste(node: AccessibilityNodeInfo, text: String): Boolean {
        if (!node.refresh() || node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_PASTE }) return false
        val old = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val a = node.textSelectionStart
        copy(service, if (a in 0..old.length) Joiner.fit(text, old.substring(0, a), "") else text)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    companion object {
        private const val NEAR = 400

        fun copy(context: Context, text: String) {
            val clip = ClipData.newPlainText("Whispr", text)
            // keeps the text out of the clipboard preview on screen
            clip.description.extras = PersistableBundle().apply {
                putBoolean(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }
    }
}
