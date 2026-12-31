package com.wboard.ime.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.wboard.ime.R
import com.wboard.ime.prediction.UserBigramStore
import com.wboard.ime.prediction.UserLexiconStore
import com.wboard.ime.prediction.UserShortcutsStore
import com.wboard.ime.prefs.WBoardPrefs

class SettingsActivity : Activity() {

    private lateinit var prefs: WBoardPrefs
    private lateinit var userLexiconStore: UserLexiconStore
    private lateinit var userBigramStore: UserBigramStore
    private lateinit var userShortcutsStore: UserShortcutsStore

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(CompanionTheme.wrapBaseContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = WBoardPrefs(this)
        userLexiconStore = UserLexiconStore(this)
        userBigramStore = UserBigramStore(this)
        userShortcutsStore = UserShortcutsStore(this)

        val root = findViewById<View>(R.id.settings_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val pad = (18 * resources.displayMetrics.density).toInt()
            v.setPadding(pad, pad + bars.top, pad, pad + bars.bottom)
            insets
        }

        findViewById<Button>(R.id.btn_back).setOnClickListener { finish() }

        setupSpinners()
        setupSwitches()

        findViewById<Button>(R.id.btn_clear_learned).setOnClickListener {
            val cleared = userLexiconStore.clear()
            userBigramStore.clear()
            // Signal the IME service (same process) to rebuild its
            // in-memory engine now, not at next restart.
            prefs.requestLearnedWordsClear()
            Toast.makeText(
                this,
                getString(R.string.toast_learned_cleared, cleared),
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<Button>(R.id.btn_manage_shortcuts).setOnClickListener {
            showShortcutsDialog()
        }

        findViewById<Button>(R.id.btn_export_data).setOnClickListener {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, "wboard_shortcuts_backup.tsv")
            }
            startActivityForResult(intent, REQ_EXPORT_BACKUP)
        }

        findViewById<Button>(R.id.btn_import_data).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/*"
            }
            startActivityForResult(intent, REQ_IMPORT_BACKUP)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_EXPORT_BACKUP -> {
                val ok = runCatching {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(userShortcutsStore.exportTsv().toByteArray(Charsets.UTF_8))
                    }
                }.isSuccess
                Toast.makeText(
                    this,
                    getString(if (ok) R.string.toast_backup_exported else R.string.toast_backup_failed),
                    Toast.LENGTH_SHORT
                ).show()
            }
            REQ_IMPORT_BACKUP -> {
                val count = runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        userShortcutsStore.importTsv(input.bufferedReader(Charsets.UTF_8).readText())
                    } ?: 0
                }.getOrElse { -1 }
                if (count >= 0) {
                    prefs.notifyShortcutsUpdated()
                    Toast.makeText(
                        this,
                        getString(R.string.toast_backup_imported, count),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(this, getString(R.string.toast_backup_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showShortcutsDialog() {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val triggerInput = EditText(this).apply {
            hint = getString(R.string.shortcuts_trigger_hint)
            isSingleLine = true
        }
        val expansionInput = EditText(this).apply {
            hint = getString(R.string.shortcuts_expansion_hint)
        }
        container.addView(triggerInput)
        container.addView(expansionInput)

        val entries = userShortcutsStore.load()
        if (entries.isEmpty()) {
            container.addView(
                TextView(this).apply {
                    text = getString(R.string.shortcuts_empty)
                    setPadding(0, (8 * d).toInt(), 0, 0)
                }
            )
        } else {
            for ((k, v) in entries) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (6 * d).toInt(), 0, 0)
                }
                row.addView(
                    TextView(this).apply {
                        text = "$k → $v"
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                )
                row.addView(
                    Button(this).apply {
                        text = "✕"
                        isAllCaps = false
                        minWidth = 0
                        minimumWidth = 0
                        tag = k
                        setOnClickListener {
                            userShortcutsStore.remove(k)
                            prefs.notifyShortcutsUpdated()
                            showShortcutsDialog()
                        }
                    }
                )
                container.addView(row)
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.shortcuts_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.shortcuts_add) { _, _ ->
                val trig = triggerInput.text.toString().trim()
                val exp = expansionInput.text.toString().trim()
                if (trig.isNotEmpty() && exp.isNotEmpty()) {
                    userShortcutsStore.put(trig, exp)
                    prefs.notifyShortcutsUpdated()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
        val dialog = builder.create()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child is LinearLayout && child.childCount >= 2) {
                val delBtn = child.getChildAt(1) as? Button
                val existingClick = delBtn?.tag as? String
                if (existingClick != null) {
                    delBtn.setOnClickListener {
                        userShortcutsStore.remove(existingClick)
                        prefs.notifyShortcutsUpdated()
                        dialog.dismiss()
                        showShortcutsDialog()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun setupSpinners() {
        val themeSpinner = findViewById<Spinner>(R.id.spinner_theme)
        val themes = WBoardPrefs.ThemeMode.entries
        themeSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            themes.map { it.label }
        )
        themeSpinner.setSelection(themes.indexOf(prefs.themeMode).coerceAtLeast(0))
        var appliedTheme = prefs.themeMode
        themeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val selected = themes[pos]
                prefs.themeMode = selected
                // Changing the theme re-wraps the base context (see
                // attachBaseContext); recreate so this activity picks
                // it up immediately. Guarded against the listener's
                // initial fire to avoid a recreate loop.
                if (selected != appliedTheme) {
                    appliedTheme = selected
                    recreate()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        val heightSpinner = findViewById<Spinner>(R.id.spinner_height)
        val heights = WBoardPrefs.HeightPreset.entries
        heightSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            heights.map { it.label }
        )
        heightSpinner.setSelection(heights.indexOf(prefs.heightPreset).coerceAtLeast(0))
        var appliedHeight = prefs.heightPreset
        heightSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val selected = heights[pos]
                prefs.heightPreset = selected
                // A new global preset supersedes per-app height memory.
                if (selected != appliedHeight) {
                    appliedHeight = selected
                    prefs.clearAppHeightScales()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        val hapticSpinner = findViewById<Spinner>(R.id.spinner_haptic_intensity)
        val intensities = WBoardPrefs.HapticIntensity.entries
        hapticSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            intensities.map { it.label }
        )
        hapticSpinner.setSelection(intensities.indexOf(prefs.hapticIntensity).coerceAtLeast(0))
        hapticSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                prefs.hapticIntensity = intensities[pos]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        val oneHandedSpinner = findViewById<Spinner>(R.id.spinner_one_handed)
        val oneHandedModes = WBoardPrefs.OneHandedMode.entries
        oneHandedSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            oneHandedModes.map { it.label }
        )
        oneHandedSpinner.setSelection(oneHandedModes.indexOf(prefs.oneHandedMode).coerceAtLeast(0))
        oneHandedSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                prefs.oneHandedMode = oneHandedModes[pos]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupSwitches() {
        bindSwitch(R.id.switch_number_row, prefs.showNumberRow) { prefs.showNumberRow = it }
        bindSwitch(R.id.switch_key_popup, prefs.keyPopupEnabled) { prefs.keyPopupEnabled = it }
        bindSwitch(R.id.switch_haptics, prefs.hapticFeedbackEnabled) { prefs.hapticFeedbackEnabled = it }
        bindSwitch(R.id.switch_key_sound, prefs.keySoundEnabled) { prefs.keySoundEnabled = it }

        bindSwitch(R.id.switch_predictions, prefs.predictionsEnabled) { prefs.predictionsEnabled = it }
        bindSwitch(R.id.switch_autocorrect, prefs.autocorrectEnabled) { prefs.autocorrectEnabled = it }
        bindSwitch(R.id.switch_shorthand, prefs.shorthandExpansionEnabled) { prefs.shorthandExpansionEnabled = it }
        bindSwitch(R.id.switch_auto_caps, prefs.autoCapitalizeEnabled) { prefs.autoCapitalizeEnabled = it }
        bindSwitch(R.id.switch_double_space, prefs.doubleSpacePeriodEnabled) { prefs.doubleSpacePeriodEnabled = it }
        bindSwitch(R.id.switch_learn_words, prefs.learnWordsLocally) { prefs.learnWordsLocally = it }

        bindSwitch(R.id.switch_voice_enabled, prefs.voiceInputEnabled) { prefs.voiceInputEnabled = it }
        bindSwitch(R.id.switch_voice_punct, prefs.voicePunctuationEnabled) { prefs.voicePunctuationEnabled = it }

        bindSwitch(R.id.switch_clipboard_enabled, prefs.clipboardEnabled) { prefs.clipboardEnabled = it }
        bindSwitch(R.id.switch_clipboard_history, prefs.clipboardHistoryEnabled) { prefs.clipboardHistoryEnabled = it }
    }

    private fun bindSwitch(id: Int, initial: Boolean, onChanged: (Boolean) -> Unit) {
        findViewById<Switch>(id).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onChanged(checked) }
        }
    }

    companion object {
        private const val REQ_EXPORT_BACKUP = 4101
        private const val REQ_IMPORT_BACKUP = 4102
    }
}
