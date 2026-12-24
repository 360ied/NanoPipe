package org.schabi.newpipe.util

import android.content.Context
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AppCompatActivity
import org.schabi.newpipe.R

/**
 * Shows a text field in the action bar which locally filters the list of a fragment.
 *
 * @param onClosed called after the field has been closed by the user or by [close]
 */
class ToolbarFilterHelper @JvmOverloads constructor(
    private val activity: AppCompatActivity,
    private val onFilterChanged: (String) -> Unit,
    private val onClosed: () -> Unit = {}
) {
    private var ownView: View? = null
    private var editText: EditText? = null

    /** Whether the action bar shows this field, and not the one of another fragment. */
    val isActive: Boolean
        get() = ownView != null && activity.supportActionBar?.customView === ownView

    /**
     * @param initialText shown without calling [onFilterChanged]
     * @param showKeyboard false when bringing back a field the user is not about to type in
     */
    @JvmOverloads
    fun open(initialText: String = "", showKeyboard: Boolean = true) {
        val actionBar = activity.supportActionBar ?: return
        val customView = LayoutInflater.from(activity)
            .inflate(R.layout.local_playlist_search_toolbar, null, false)
        actionBar.setDisplayShowTitleEnabled(false)
        actionBar.setCustomView(
            customView,
            ActionBar.LayoutParams(ActionBar.LayoutParams.MATCH_PARENT, ActionBar.LayoutParams.MATCH_PARENT)
        )
        actionBar.setDisplayShowCustomEnabled(true)
        activity.invalidateOptionsMenu()

        val editText = customView.findViewById<EditText>(R.id.toolbar_search_edit_text_local)
        editText.setText(initialText)
        editText.setSelection(initialText.length)
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                onFilterChanged(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        customView.findViewById<View>(R.id.toolbar_search_clear_local).setOnClickListener {
            if (TextUtils.isEmpty(editText.text)) {
                close()
            } else {
                editText.setText("")
            }
        }
        ownView = customView
        this.editText = editText
        if (showKeyboard) {
            editText.post { KeyboardUtil.showKeyboard(activity, editText) }
        }
    }

    fun close() {
        if (!removeView()) {
            return
        }
        onFilterChanged("")
        hideKeyboard()
        onClosed()
    }

    /**
     * Takes the field out of the shared action bar without touching the filter, for a fragment
     * that stops being the visible one. Does nothing if another fragment took over the action bar.
     */
    fun detach() {
        if (isActive) {
            hideKeyboard()
            removeView()
        }
        ownView = null
        editText = null
    }

    /** Leaves the text field, e.g. because the user touched the list. */
    fun clearFocus() {
        val field = editText ?: return
        if (field.hasFocus()) {
            KeyboardUtil.hideKeyboard(activity, field)
        }
    }

    private fun removeView(): Boolean {
        val actionBar = activity.supportActionBar ?: return false
        if (!isActive) {
            return false
        }
        actionBar.customView = null
        actionBar.setDisplayShowCustomEnabled(false)
        actionBar.setDisplayShowTitleEnabled(true)
        activity.invalidateOptionsMenu()
        ownView = null
        editText = null
        return true
    }

    private fun hideKeyboard() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
    }
}
