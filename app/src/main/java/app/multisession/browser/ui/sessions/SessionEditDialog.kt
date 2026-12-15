package app.multisession.browser.ui.sessions

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import app.multisession.browser.BrowserApp
import app.multisession.browser.R
import app.multisession.browser.data.db.SessionEntity
import app.multisession.browser.session.SessionManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Create / rename a session: name, colour and (for new sessions) the private flag. */
object SessionEditDialog {

    fun show(context: Context, existing: SessionEntity?, onDone: (name: String, color: Int, isPrivate: Boolean) -> Unit) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_session_edit, null)
        val nameInput = view.findViewById<EditText>(R.id.sessionNameInput)
        val nameLayout = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.sessionNameLayout)
        val colorRow = view.findViewById<LinearLayout>(R.id.colorRow)
        val privateCheck = view.findViewById<CheckBox>(R.id.privateCheck)
        val privateHint = view.findViewById<TextView>(R.id.privateHint)
        privateCheck.isVisible = existing == null
        privateHint.isVisible = existing == null

        nameInput.setText(existing?.name ?: "")
        var selected = existing?.color ?: SessionManager.PALETTE[0]
        val density = context.resources.displayMetrics.density
        val size = (36 * density).toInt()
        val swatches = mutableListOf<Pair<Int, View>>()

        fun render() {
            swatches.forEach { (color, v) ->
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    if (color == selected) setStroke((3 * density).toInt(), if (isDark(color)) Color.WHITE else Color.BLACK)
                }
            }
        }

        SessionManager.PALETTE.forEach { color ->
            val v = View(context)
            val lp = LinearLayout.LayoutParams(size, size).apply { marginEnd = (10 * density).toInt() }
            v.layoutParams = lp
            v.contentDescription = context.getString(R.string.cd_color)
            v.setOnClickListener { selected = color; render() }
            colorRow.addView(v)
            swatches += color to v
        }
        render()

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(if (existing == null) R.string.new_session else R.string.edit_session)
            .setView(view)
            .setPositiveButton(if (existing == null) R.string.create else R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        // v2.3.2-beta-4: session names are unique (case-insensitive); a clash keeps the dialog
        // open with an inline error instead of silently creating a second same-named session.
        // The effective name mirrors SessionManager.create/update rules (trim, empty -> default
        // for new / keep old for rename).
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val raw = nameInput.text.toString()
                val effective = raw.trim().ifEmpty {
                    when {
                        existing != null -> existing.name
                        else -> context.getString(
                            if (privateCheck.isChecked) R.string.incognito_session_name else R.string.default_session_name
                        )
                    }
                }
                // Skip the check when the name is unchanged: pre-existing duplicates (from
                // programmatic paths) must not block a colour-only edit.
                val unchanged = existing != null && effective.equals(existing.name, ignoreCase = true)
                val clash = !unchanged && BrowserApp.core().sessions.sessions.value.any {
                    it.id != existing?.id && it.name.trim().equals(effective, ignoreCase = true)
                }
                if (clash) {
                    // Error on the layout, not the EditText: TextInputEditText does not forward
                    // setError to its TextInputLayout, so the Material inline line would stay empty.
                    nameLayout.error = context.getString(R.string.session_name_taken)
                } else {
                    nameLayout.error = null
                    onDone(raw, selected, privateCheck.isChecked)
                    dialog.dismiss()
                }
            }
        }
        nameInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { nameLayout.error = null }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        dialog.show()
        nameInput.requestFocus()
    }

    private fun isDark(color: Int): Boolean {
        val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        return (0.299 * r + 0.587 * g + 0.114 * b) < 140
    }
}
