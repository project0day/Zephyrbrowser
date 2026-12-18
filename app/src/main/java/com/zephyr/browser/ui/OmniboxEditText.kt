package com.zephyr.browser.ui

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText

/**
 * v1.9.27: the address field with INLINE autocomplete (typed «yo» → «yo|utube.com»,
 * the added part selected), the way Chrome and Firefox do it.
 *
 * The completion is plain selected text after what the user typed, so Go / Enter
 * submits the whole address and a tap or → accepts it. What makes it safe with a
 * soft keyboard: every edit the keyboard sends (a new letter, a composing update,
 * a backspace) first REMOVES the completion, so the keyboard only ever edits the
 * user's own text. A backspace with a completion showing just drops the completion.
 */
class OmniboxEditText @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = android.R.attr.editTextStyle
) : EditText(context, attrs, defStyle) {

    /** Start of the completion in the text, -1 when none is shown. */
    private var autoStart = -1
    /** True while this view itself changes the text (watchers ignore it). */
    var applying = false
        private set

    /** The text the user typed — without the completion. */
    val typedText: String
        get() {
            val t = text?.toString().orEmpty()
            return if (autoStart in 0..t.length) t.substring(0, autoStart) else t
        }

    val hasCompletion: Boolean get() = autoStart >= 0

    /** Shows [completion] after the typed text when the field still holds exactly
     *  [typed] with the cursor at its end. */
    fun showCompletion(typed: String, completion: String) {
        if (completion.isEmpty() || !hasFocus()) return
        val e = text ?: return
        if (autoStart >= 0 || e.toString() != typed) return
        if (selectionStart != typed.length || selectionEnd != typed.length) return
        applying = true
        try {
            e.append(completion)
            autoStart = typed.length
            setSelection(typed.length, e.length)
        } finally { applying = false }
    }

    /** Takes the completion away; true when there was one. */
    fun removeCompletion(): Boolean {
        val start = autoStart
        if (start < 0) return false
        autoStart = -1
        val e = text ?: return true
        if (start <= e.length) {
            applying = true
            try { e.delete(start, e.length) } finally { applying = false }
        }
        return true
    }

    /** Forgets the completion without touching the text (it becomes typed text). */
    private fun acceptCompletion() { autoStart = -1 }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (applying || autoStart < 0) return
        val len = text?.length ?: 0
        // the cursor moved elsewhere (a tap, →): the completion is now the user's text
        if (selStart != autoStart || selEnd != len) acceptCompletion()
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        autoStart = -1
        super.setText(text, type)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        if (!focused) autoStart = -1
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DEL && removeCompletion()) return true
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && hasCompletion) {
            acceptCompletion(); setSelection(text?.length ?: 0); return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(ic, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                removeCompletion()
                return super.commitText(text, newCursorPosition)
            }
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                removeCompletion()
                return super.setComposingText(text, newCursorPosition)
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (removeCompletion()) return true
                return super.deleteSurroundingText(beforeLength, afterLength)
            }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_DEL && hasCompletion) {
                    if (event.action == KeyEvent.ACTION_DOWN) removeCompletion()
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

}
