package app.multisession.browser.ui.settings

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import app.multisession.browser.BrowserApp
import app.multisession.browser.BuildConfig
import app.multisession.browser.R
import app.multisession.browser.core.Prefs
import app.multisession.browser.downloads.DownloadTypes
import app.multisession.browser.ui.browser.BrowserActivity
import app.multisession.browser.ui.downloads.DownloadsActivity
import app.multisession.browser.ui.library.SimpleListActivity
import app.multisession.browser.ui.storage.StorageActivity
import app.multisession.browser.update.StableRelease
import app.multisession.browser.update.UpdateChecker
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.settingsContainer, SettingsFragment()).commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish(); return true
    }
}

class SettingsFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {

    private val core get() = BrowserApp.core()

    /** v2.3.0-stable: update APKs land in public Downloads; Android 9 needs the legacy write grant first. */
    private var pendingUpdate: StableRelease? = null
    private val updatePermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val info = pendingUpdate
        pendingUpdate = null
        when {
            info == null -> {}
            granted -> launchUpdateDownload(info)
            else -> toast(R.string.perm_storage_denied)
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        findPreference<EditTextPreference>(Prefs.KEY_CUSTOM_SEARCH)?.setOnBindEditTextListener { it.hint = "https://example.com/search?q=%s" }

        // v2.2.0-stable: About moved to its own page - this button opens it (summary = version).
        findPreference<Preference>("about")?.let { p ->
            val info = requireContext().packageManager.getPackageInfo(requireContext().packageName, 0)
            p.summary = "${info.versionName} (${info.longVersionCode})"
            p.setOnPreferenceClickListener {
                startActivity(Intent(requireContext(), AboutActivity::class.java))
                true
            }
        }

        // v2.3.0-stable: one-tap stable update check (GitHub releases/latest never returns betas).
        findPreference<Preference>("check_update")?.setOnPreferenceClickListener { checkForUpdate(); true }

        // v2.3.2-beta-4: file-manager style storage screen (per-session folders with sizes).
        findPreference<Preference>("storage")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), StorageActivity::class.java)); true
        }

        findPreference<Preference>("clear_session_cookies")?.setOnPreferenceClickListener { confirm(R.string.clear_cookies) { s -> core.sessions.clearData(s, cookies = true, storage = false, cache = false, history = false) }; true }
        findPreference<Preference>("clear_session_storage")?.setOnPreferenceClickListener { confirm(R.string.clear_storage) { s -> core.sessions.clearData(s, cookies = false, storage = true, cache = false, history = false) }; true }
        findPreference<Preference>("clear_session_cache")?.setOnPreferenceClickListener { confirm(R.string.clear_cache) { s -> core.sessions.clearData(s, cookies = false, storage = false, cache = true, history = false) }; true }
        findPreference<Preference>("clear_session_history")?.setOnPreferenceClickListener { confirm(R.string.clear_history) { s -> core.sessions.clearData(s, cookies = false, storage = false, cache = false, history = true) }; true }
        findPreference<Preference>("clear_all_history")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.clear_all_history).setMessage(R.string.clear_all_history_confirm)
                .setPositiveButton(R.string.clear) { _, _ -> lifecycleScope.launch { core.persistNow { core.repo.history.clearAll() }; toast(R.string.done) } }
                .setNegativeButton(android.R.string.cancel, null).show()
            true
        }

        // v2.3.1-stable: legal pages live in the repo; open them in the browser (singleTask delivers via onNewIntent).
        val openLegal = { url: String ->
            startActivity(Intent(requireContext(), BrowserActivity::class.java)
                .putExtra(SimpleListActivity.EXTRA_OPEN_URL, url)
                .putExtra(SimpleListActivity.EXTRA_IN_NEW_TAB, true))
        }
        findPreference<Preference>("privacy_policy")?.setOnPreferenceClickListener {
            openLegal("https://github.com/Qmgamerzyt/MultiSessionBrowser/blob/main/PRIVACY.md"); true
        }
        findPreference<Preference>("terms_of_service")?.setOnPreferenceClickListener {
            openLegal("https://github.com/Qmgamerzyt/MultiSessionBrowser/blob/main/TERMS.md"); true
        }
    }

    private fun confirm(titleRes: Int, action: suspend (String) -> Unit) {
        val session = core.sessions.active.value ?: return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(titleRes) + " · " + session.name)
            .setMessage(if (core.isolation.isIsolated) R.string.reset_session_confirm else R.string.reset_session_confirm_shared)
            .setPositiveButton(R.string.clear) { _, _ -> lifecycleScope.launch { action(session.id); toast(R.string.done) } }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(res: Int) {
        view?.let { Snackbar.make(it, res, Snackbar.LENGTH_SHORT).show() }
    }

    /** v2.3.0-stable: on-demand check (always hits the network) + one of three result dialogs. */
    private fun checkForUpdate() {
        toast(R.string.upd_checking)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { UpdateChecker.check(force = true) }
            val ctx = context ?: return@launch
            if (!isAdded) return@launch
            res.fold(
                onSuccess = { info ->
                    MaterialAlertDialogBuilder(ctx)
                        .setMessage(
                            if (info == null) getString(R.string.upd_latest_msg, BuildConfig.VERSION_NAME)
                            else getString(R.string.upd_update_msg, info.version, BuildConfig.VERSION_NAME)
                        )
                        .apply {
                            if (info == null) setPositiveButton(R.string.upd_ok, null)
                            else {
                                setTitle(R.string.upd_update_title)
                                setPositiveButton(R.string.upd_update) { _, _ -> startUpdate(info) }
                                setNegativeButton(R.string.upd_later, null)
                            }
                        }
                        .show()
                },
                onFailure = {
                    MaterialAlertDialogBuilder(ctx).setMessage(R.string.upd_failed)
                        .setPositiveButton(R.string.upd_ok, null).show()
                },
            )
        }
    }

    private fun startUpdate(info: StableRelease) {
        if (core.downloads.needsStoragePermission(requireContext())) {
            pendingUpdate = info
            updatePermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else launchUpdateDownload(info)
    }

    private fun launchUpdateDownload(info: StableRelease) {
        core.downloads.enqueue(info.apkUrl, info.apkName, DownloadTypes.APK_MIME)
        toast(R.string.upd_download_started)
        startActivity(Intent(requireContext(), DownloadsActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        Prefs.registerListener(this)
    }

    override fun onPause() {
        super.onPause()
        Prefs.unregisterListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            Prefs.KEY_THEME -> AppCompatDelegate.setDefaultNightMode(Prefs.nightMode())
            // The global default changed: the tab on screen has to follow it now. Tabs in the
            // background pick it up when they become displayed (TabManager.setDisplayed).
            Prefs.KEY_PAGE_SCALE -> app.multisession.browser.engine.PageScale.applyDisplayed(core)
        }
    }
}
