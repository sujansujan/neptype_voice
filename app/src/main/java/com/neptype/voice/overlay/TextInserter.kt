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
    val copiedToClipboard: Boolean,
    val targetPackage: String? = null,
    val fieldTextAfter: String? = null
)

/**
 * Inserts transcribed Nepali text into the currently focused editable field
 * via AccessibilityService, with clipboard-paste and clipboard-copy fallbacks.
 */
object TextInserter {

    private const val TAG = "NepTypeTextInserter"
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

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
                    val pkg = focused.packageName?.toString()
                    val directAfter = tryDirectSetText(focused, clean, smartSpacing)
                    if (directAfter != null) {
                        return InsertResult(
                            insertedDirectly = true,
                            copiedToClipboard = false,
                            targetPackage = pkg,
                            fieldTextAfter = directAfter
                        )
                    }
                    if (tryClipboardPaste(focused, context, clean, restoreClipboardAfterPaste)) {
                        val pastedAfter = readNodeTextIfNotHint(focused)
                        return InsertResult(
                            insertedDirectly = true,
                            copiedToClipboard = false,
                            targetPackage = pkg,
                            fieldTextAfter = pastedAfter
                        )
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

    private fun readNodeTextIfNotHint(node: AccessibilityNodeInfo): String? {
        return runCatching {
            if (!node.refresh()) return@runCatching null
            val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
            if (showingHint) null else node.text?.toString()
        }.getOrNull()
    }

    private fun tryDirectSetText(
        node: AccessibilityNodeInfo,
        insertText: String,
        smartSpacing: Boolean
    ): String? {
        val supportsSet = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        if (!supportsSet || !node.isEditable) {
            return null
        }

        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        val rawText = node.text?.toString() ?: ""
        val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString() else null
        val rawStart = node.textSelectionStart
        val rawEnd = node.textSelectionEnd

        Log.d(
            TAG,
            "tryDirectSetText pkg=${node.packageName} text='$rawText' hint='$hintText' " +
                "showingHint=$showingHint sel=$rawStart..$rawEnd"
        )

        val resolved = resolveExistingText(
            rawText = rawText,
            hintText = hintText,
            isShowingHint = showingHint,
            selStart = rawStart,
            selEnd = rawEnd
        )
        if (resolved.preferPasteFallback) {
            // Ambiguous placeholder-like text with an active cursor: let ACTION_PASTE insert
            // into the real Editable buffer so hints are never copied while real text is preserved.
            return null
        }
        val existing = resolved.text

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
            return null
        }

        var confirmedText = updated
        // Verify the field actually accepted ACTION_SET_TEXT (some WebViews/editors return true but ignore it)
        if (node.refresh()) {
            val nowShowingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
            val afterText = if (nowShowingHint) "" else (node.text?.toString() ?: "")
            val actuallyChanged = afterText != existing && (
                afterText.contains(insertText) || afterText.length >= existing.length
            )
            if (!actuallyChanged && existing != updated) {
                Log.w(TAG, "ACTION_SET_TEXT returned true but node text did not update; falling back to ACTION_PASTE")
                return null
            }
            if (afterText.isNotEmpty()) {
                confirmedText = afterText
            }
        }

        val selArgs = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        return confirmedText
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

    internal data class ExistingTextResolution(
        val text: String,
        val preferPasteFallback: Boolean = false
    )

    internal fun resolveExistingText(
        rawText: String,
        hintText: String?,
        isShowingHint: Boolean,
        selStart: Int,
        selEnd: Int
    ): ExistingTextResolution {
        if (rawText.isEmpty() || isShowingHint) {
            return ExistingTextResolution("")
        }
        // Many custom EditTexts (notably WhatsApp's MentionableEntry) expose placeholder text
        // in both node.text and node.hintText while leaving isShowingHintText = false.
        if (!hintText.isNullOrEmpty() && rawText == hintText) {
            return ExistingTextResolution("")
        }
        val trimmedLower = rawText.trim().lowercase()
        val looksLikePlaceholder = trimmedLower in KNOWN_PLACEHOLDERS
        if (looksLikePlaceholder) {
            // Unset selection (-1..-1) or cursor at 0 on a known chat placeholder is always hint text.
            if (selStart <= 0 && selEnd <= 0) {
                return ExistingTextResolution("")
            }
            // If cursor is past 0 and hintText was null, prefer ACTION_PASTE so the app's real
            // Editable buffer decides without ever prepending a phantom hint word.
            return ExistingTextResolution(rawText, preferPasteFallback = true)
        }
        return ExistingTextResolution(rawText)
    }

    private val KNOWN_PLACEHOLDERS = setOf(
        "message",
        "message…",
        "message...",
        "type a message",
        "write a message",
        "send a message",
        "add a caption",
        "add a caption…",
        "add a comment",
        "add a comment…",
        "add a comment...",
        "reply",
        "reply…",
        "search",
        "search…"
    )
}
