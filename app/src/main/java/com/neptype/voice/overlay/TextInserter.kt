package com.neptype.voice.overlay

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

data class InsertResult(
    val insertedDirectly: Boolean,
    val copiedToClipboard: Boolean
)

/**
 * Inserts transcribed Nepali text into the currently focused editable field
 * via AccessibilityService, with clipboard-paste and clipboard-copy fallbacks.
 */
object TextInserter {

    private const val TAG = "NepTypeTextInserter"
    private val mainHandler = Handler(Looper.getMainLooper())

    fun insertText(
        service: AccessibilityService?,
        context: Context,
        text: String,
        smartSpacing: Boolean,
        restoreClipboardAfterPaste: Boolean
    ): InsertResult {
        val clean = text.trim()
        if (clean.isEmpty()) {
            return InsertResult(insertedDirectly = false, copiedToClipboard = false)
        }

        if (service != null) {
            val focused = findEditableFocusedNode(service)
            if (focused != null) {
                try {
                    if (tryDirectSetText(focused, clean, smartSpacing)) {
                        return InsertResult(insertedDirectly = true, copiedToClipboard = false)
                    }
                    if (tryClipboardPaste(focused, context, clean, restoreClipboardAfterPaste)) {
                        return InsertResult(insertedDirectly = true, copiedToClipboard = false)
                    }
                } finally {
                    runCatching { focused.recycle() }
                }
            }
        }

        // No focused editable field (e.g. summoned via App Intent while browsing): copy to clipboard
        copyToClipboard(context, clean)
        return InsertResult(insertedDirectly = false, copiedToClipboard = true)
    }

    fun copyToClipboard(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("NepType Voice", text))
    }

    private fun findEditableFocusedNode(service: AccessibilityService): AccessibilityNodeInfo? {
        val direct = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (direct != null && (direct.isEditable || supportsTextActions(direct))) {
            return direct
        }
        direct?.recycle()

        // Search interactive windows for an active focused editable node
        for (window in service.windows) {
            val root = window.root ?: continue
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            root.recycle()
            if (focused != null) {
                if (focused.isEditable || supportsTextActions(focused)) {
                    return focused
                }
                focused.recycle()
            }
        }
        return null
    }

    private fun supportsTextActions(node: AccessibilityNodeInfo): Boolean {
        return node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_SET_TEXT ||
                it.id == AccessibilityNodeInfo.ACTION_PASTE
        }
    }

    private fun tryDirectSetText(
        node: AccessibilityNodeInfo,
        insertText: String,
        smartSpacing: Boolean
    ): Boolean {
        val supportsSet = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        if (!supportsSet || !node.isEditable) {
            return false
        }

        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        val existing = if (showingHint) "" else (node.text?.toString() ?: "")

        val rawStart = node.textSelectionStart
        val rawEnd = node.textSelectionEnd
        val selStart = if (rawStart in 0..existing.length) rawStart else existing.length
        val selEnd = if (rawEnd in selStart..existing.length) rawEnd else selStart

        val before = existing.substring(0, selStart)
        val after = existing.substring(selEnd)

        val leadingSpace = if (
            smartSpacing &&
            before.isNotEmpty() &&
            !before.last().isWhitespace() &&
            !before.endsWith("(") &&
            !before.endsWith("\"") &&
            !before.endsWith("\n")
        ) " " else ""

        val trailingSpace = if (
            smartSpacing &&
            after.isNotEmpty() &&
            !after.first().isWhitespace()
        ) " " else ""

        val updated = before + leadingSpace + insertText + trailingSpace + after
        val newCursor = before.length + leadingSpace.length + insertText.length

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            return false
        }

        // Verify the field actually accepted ACTION_SET_TEXT (some WebViews/editors return true but ignore it)
        if (node.refresh()) {
            val nowShowingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
            val afterText = if (nowShowingHint) "" else (node.text?.toString() ?: "")
            val actuallyChanged = afterText != existing && (
                afterText.contains(insertText) || afterText.length >= existing.length
            )
            if (!actuallyChanged && existing != updated) {
                Log.w(TAG, "ACTION_SET_TEXT returned true but node text did not update; falling back to ACTION_PASTE")
                return false
            }
        }

        val selArgs = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        return true
    }

    private fun tryClipboardPaste(
        node: AccessibilityNodeInfo,
        context: Context,
        text: String,
        restoreClipboard: Boolean
    ): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val previousClip: ClipData? = if (restoreClipboard && cm.hasPrimaryClip()) {
            runCatching { cm.primaryClip }.getOrNull()
        } else {
            null
        }

        cm.setPrimaryClip(ClipData.newPlainText("NepType Voice", text))
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        Log.d(TAG, "Fallback ACTION_PASTE result=$pasted")

        if (pasted && restoreClipboard && previousClip != null) {
            mainHandler.postDelayed({
                runCatching { cm.setPrimaryClip(previousClip) }
            }, 250L)
        }
        return pasted
    }
}
