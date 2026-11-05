package com.lagradost.cloudstream3.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import androidx.core.content.edit
import com.lagradost.cloudstream3.APIHolder.allProviders
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.databinding.AddRemoveSitesBinding
import com.lagradost.cloudstream3.databinding.AddSiteInputBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.network.initClient
import com.lagradost.cloudstream3.ui.settings.Globals.beneneCount
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setSystemBarsPadding
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setToolBarScrollFlags
import com.lagradost.cloudstream3.ui.settings.SettingsFragment.Companion.setUpToolbar
import com.lagradost.cloudstream3.ui.settings.utils.getChooseFolderLauncher
import com.lagradost.cloudstream3.utils.BatteryOptimizationChecker.isAppRestricted
import com.lagradost.cloudstream3.utils.BatteryOptimizationChecker.showBatteryOptimizationDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showMultiDialog
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.USER_PROVIDER_API
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getBasePath
import com.lagradost.cloudstream3.utils.downloader.DownloadQueueManager
import java.util.Locale
import kotlin.math.roundToInt

/** Compose replacement for the classic General Settings screen.
 * The original SettingsGeneral fragment is intentionally retained as a fallback.
 */
class SettingsGeneralCompose : Fragment() {
    private var onPathPicked: (() -> Unit)? = null
    private val pathPicker = getChooseFolderLauncher { uri, path ->
        if (uri != null) {
            val ctx = context ?: CloudStreamApp.context
            if (ctx != null) {
                val visual = path ?: uri.toString()
                PreferenceManager.getDefaultSharedPreferences(ctx).edit {
                    putString(ctx.getString(R.string.download_path_key), uri.toString())
                    putString(ctx.getString(R.string.download_path_key_visual), visual)
                }
                onPathPicked?.invoke()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent { SettingsGeneralComposeContent(this@SettingsGeneralCompose) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setSystemBarsPadding()
        setUpToolbar(R.string.category_general)
        setToolBarScrollFlags()
    }

    private fun preferences() = PreferenceManager.getDefaultSharedPreferences(requireContext())

    fun openLocale(onChanged: () -> Unit) {
        val tags = appLanguages.map { it.second }
        val names = appLanguages.map { it.nameNextToFlagEmoji() }
        val currentIndex = tags.indexOf(getCurrentLocale(requireContext()))
        activity?.showDialog(names, currentIndex, getString(R.string.app_language), true, {}) { index ->
            try {
                val tag = tags.getOrNull(index) ?: return@showDialog
                CommonActivity.setLocale(activity, tag)
                preferences().edit { putString(getString(R.string.locale_key), tag) }
                onChanged()
                activity?.recreate()
            } catch (t: Throwable) { logError(t) }
        }
    }

    fun openDownloadPath(onChanged: () -> Unit) {
        onPathPicked = onChanged
        val dirs = getDownloadDirs()
        val prefs = preferences()
        val current = prefs.getString(getString(R.string.download_path_key_visual), null)
            ?: context?.let { DownloadFileManagement.getDefaultDir(it)?.filePath() }
        activity?.showBottomDialog(
            dirs + listOf(getString(R.string.custom)), dirs.indexOf(current),
            getString(R.string.download_path_pref), true, {}
        ) { index ->
            if (index == dirs.size) {
                try { pathPicker.launch(Uri.EMPTY) } catch (t: Throwable) { logError(t) }
            } else {
                dirs.getOrNull(index)?.let { path ->
                    prefs.edit {
                        putString(getString(R.string.download_path_key), path)
                        putString(getString(R.string.download_path_key_visual), path)
                    }
                    onChanged()
                }
            }
        }
    }

    private fun getDownloadDirs(): List<String> = safe {
        context?.let { ctx ->
            val defaultDir = DownloadFileManagement.getDefaultDir(ctx)?.filePath()
            val first = listOf(defaultDir)
            (try {
                val currentDir = ctx.getBasePath().let { it.first?.filePath() ?: it.second }
                first + ctx.getExternalFilesDirs("").mapNotNull { it.path } + currentDir
            } catch (_: Exception) { first }).filterNotNull().distinct()
        }
    } ?: emptyList()

    fun openBattery(onChanged: () -> Unit) {
        val ctx = context ?: return
        if (isAppRestricted(ctx)) ctx.showBatteryOptimizationDialog()
        else showToast(R.string.app_unrestricted_toast)
        onChanged()
    }

    fun openDns(onChanged: () -> Unit) {
        val names = resources.getStringArray(R.array.dns_pref)
        val values = resources.getIntArray(R.array.dns_pref_values)
        val current = preferences().getInt(getString(R.string.dns_pref), 0)
        activity?.showBottomDialog(names.toList(), values.indexOf(current), getString(R.string.dns_pref), true, {}) { index ->
            values.getOrNull(index)?.let { selected ->
                preferences().edit { putInt(getString(R.string.dns_pref), selected) }
                (context ?: CloudStreamApp.context)?.let { ctx -> app.initClient(ctx) }
                onChanged()
            }
        }
    }

    fun openLegalNotice() {
        AlertDialog.Builder(requireContext(), R.style.AlertDialogCustom)
            .setTitle(R.string.legal_notice)
            .setMessage(R.string.legal_notice_text)
            .show()
    }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun currentSites(): MutableList<SettingsGeneral.CustomSite> =
        getKey<Array<SettingsGeneral.CustomSite>>(USER_PROVIDER_API)?.toMutableList() ?: mutableListOf()

    fun openSiteManager() {
        if (currentSites().isEmpty()) showAddSite() else showAddOrDeleteSite()
    }

    private fun showAddSite() {
        val providers = allProviders.distinctBy { it::class }.sortedBy { it.name }
        activity?.showDialog(providers.map { "${it.name} (${it.mainUrl})" }, -1,
            getString(R.string.add_site_pref), true, {}) { selection ->
            val provider = providers.getOrNull(selection) ?: return@showDialog
            val binding = AddSiteInputBinding.inflate(layoutInflater, null, false)
            val dialog = AlertDialog.Builder(requireContext(), R.style.AlertDialogCustom).setView(binding.root).create()
            dialog.show()
            binding.text2.text = provider.name
            binding.applyBtt.setOnClickListener {
                val name = binding.siteNameInput.text?.toString()
                val url = binding.siteUrlInput.text?.toString()
                val lang = binding.siteLangInput.text?.toString()
                val realLang = if (lang.isNullOrBlank()) provider.lang else lang
                val simpleName = provider::class.simpleName
                if (url.isNullOrBlank() || name.isNullOrBlank() || simpleName == null) {
                    showToast(R.string.error_invalid_data, Toast.LENGTH_SHORT)
                    return@setOnClickListener
                }
                val sites = currentSites()
                sites.add(SettingsGeneral.CustomSite(simpleName, name, url, realLang))
                setKey(USER_PROVIDER_API, sites.toTypedArray())
                MainActivity.afterPluginsLoadedEvent.invoke(false)
                dialog.dismissSafe(activity)
            }
            binding.cancelBtt.setOnClickListener { dialog.dismissSafe(activity) }
        }
    }

    private fun showDeleteSites() {
        val sites = currentSites()
        activity?.showMultiDialog(sites.map { it.name }, listOf(), getString(R.string.remove_site_pref), {}) { indexes ->
            sites.removeAll(indexes.mapNotNull { sites.getOrNull(it) })
            setKey(USER_PROVIDER_API, sites.toTypedArray())
        }
    }

    private fun showAddOrDeleteSite() {
        val binding = AddRemoveSitesBinding.inflate(layoutInflater, null, false)
        val dialog = AlertDialog.Builder(requireContext(), R.style.AlertDialogCustom).setView(binding.root).create()
        dialog.show()
        binding.addSite.setOnClickListener { showAddSite(); dialog.dismissSafe(activity) }
        binding.removeSite.setOnClickListener { showDeleteSites(); dialog.dismissSafe(activity) }
    }

    fun toggleJsdelivr(enabled: Boolean) {
        val key = getString(R.string.jsdelivr_proxy_key)
        setKey(key, enabled)
        preferences().edit { putBoolean(key, enabled) }
    }

    fun saveParallel(value: Int) {
        preferences().edit { putInt(getString(R.string.download_parallel_key), value) }
        DownloadQueueManager.forceRefreshQueue()
    }

    fun saveConcurrent(value: Int) {
        preferences().edit { putInt(getString(R.string.download_concurrent_key), value) }
    }

    fun openExternal(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (t: Throwable) { logError(t) }
    }

    fun incrementBenene(onChanged: () -> Unit) {
        try {
            val key = getString(R.string.benene_count)
            val next = preferences().getInt(key, 0) + 1
            preferences().edit { putInt(key, next) }
            beneneCount = next
            if (next % 20 == 0) activity?.navigate(R.id.action_navigation_settings_general_to_easterEggMonkeFragment)
            onChanged()
        } catch (t: Throwable) { logError(t) }
    }
}

@Composable
private fun SettingsGeneralComposeContent(fragment: SettingsGeneralCompose) {
    val context = LocalContext.current
    val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    var refresh by remember { mutableStateOf(0) }
    // Reading refresh deliberately invalidates preference-backed snapshots after callbacks.
    @Suppress("UNUSED_EXPRESSION") val refreshToken = refresh
    val downloadPath = remember(refresh) {
        prefs.getString(context.getString(R.string.download_path_key_visual), null)
            ?: DownloadFileManagement.getDefaultDir(context)?.filePath()
            ?: context.getString(R.string.custom)
    }
    val parallel = remember(refresh) { prefs.getInt(context.getString(R.string.download_parallel_key), 3).coerceIn(1, 10) }
    val concurrent = remember(refresh) { prefs.getInt(context.getString(R.string.download_concurrent_key), 3).coerceIn(1, 10) }
    val dnsValue = remember(refresh) { prefs.getInt(context.getString(R.string.dns_pref), 0) }
    val dnsLabel = remember(refresh) {
        val values = context.resources.getIntArray(R.array.dns_pref_values)
        val names = context.resources.getStringArray(R.array.dns_pref)
        names.getOrNull(values.indexOf(dnsValue)) ?: context.getString(R.string.dns_pref)
    }
    val proxyKey = context.getString(R.string.jsdelivr_proxy_key)
    val proxyEnabled = remember(refresh) { prefs.getBoolean(proxyKey, getKey(proxyKey, false) ?: false) }
    val benene = remember(refresh) { prefs.getInt(context.getString(R.string.benene_count), 0) }

    MaterialTheme {
        Surface(color = MaterialTheme.colorScheme.background) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item { SettingsSectionTitle(context.getString(R.string.category_general)) }
                item { SettingsRow(context.getString(R.string.app_language), getCurrentLocale(context)) { fragment.openLocale { refresh++ } } }
                item { SettingsRow(context.getString(R.string.legal_notice), null) { fragment.openLegalNotice() } }
                item {
                    val summary = if (benene <= 0) context.getString(R.string.benene_count_text_none)
                        else context.getString(R.string.benene_count_text, benene)
                    SettingsRow(context.getString(R.string.benene), summary) { fragment.incrementBenene { refresh++ } }
                }
                item { SettingsSectionTitle(context.getString(R.string.title_downloads)) }
                item { SettingsRow(context.getString(R.string.download_path_pref), downloadPath) { fragment.openDownloadPath { refresh++ } } }
                item {
                    SliderSetting(
                        title = context.getString(R.string.parallel_downloads),
                        subtitle = context.getString(R.string.download_parallel_settings_des),
                        value = parallel,
                        onCommit = { fragment.saveParallel(it); refresh++ }
                    )
                }
                item {
                    SliderSetting(
                        title = context.getString(R.string.concurrent_connections),
                        subtitle = context.getString(R.string.concurrent_connections_settings_des),
                        value = concurrent,
                        onCommit = { fragment.saveConcurrent(it); refresh++ }
                    )
                }
                item { SettingsRow(context.getString(R.string.battery_dialog_title), null) { fragment.openBattery { refresh++ } } }
                item { SettingsSectionTitle(context.getString(R.string.pref_category_bypass)) }
                item { SettingsRow(context.getString(R.string.add_site_pref), context.getString(R.string.add_site_summary)) { fragment.openSiteManager(); refresh++ } }
                item { SettingsRow(context.getString(R.string.dns_pref), dnsLabel) { fragment.openDns { refresh++ } } }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { fragment.toggleJsdelivr(!proxyEnabled); refresh++ }.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(context.getString(R.string.jsdelivr_proxy), style = MaterialTheme.typography.titleMedium)
                            Text(context.getString(R.string.jsdelivr_proxy_summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = proxyEnabled, onCheckedChange = { fragment.toggleJsdelivr(it); refresh++ })
                    }
                }
                item { SettingsSectionTitle(context.getString(R.string.pref_category_links)) }
                item { SettingsRow(context.getString(R.string.github), "https://github.com/recloudstream/cloudstream") { fragment.openExternal("https://github.com/recloudstream/cloudstream") } }
                item { SettingsRow(context.getString(R.string.lightnovel), "https://github.com/LagradOst/QuickNovel") { fragment.openExternal("https://github.com/LagradOst/QuickNovel") } }
                item { SettingsRow(context.getString(R.string.discord), "https://discord.gg/5Hus6fM") { fragment.openExternal("https://discord.gg/5Hus6fM") } }
                item { SettingsRow(context.getString(R.string.cs3wiki), "https://cloudstream.miraheze.org/") { fragment.openExternal("https://cloudstream.miraheze.org/") } }
            }
        }
    }
}

@Composable
private fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 18.dp, bottom = 4.dp)
    )
}

@Composable
private fun SettingsRow(title: String, subtitle: String?, onClick: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SliderSetting(title: String, subtitle: String, value: Int, onCommit: (Int) -> Unit) {
    var sliderValue by remember(value) { mutableStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(sliderValue.roundToInt().toString(), style = MaterialTheme.typography.titleMedium)
        }
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            valueRange = 1f..10f,
            steps = 8,
            onValueChangeFinished = { onCommit(sliderValue.roundToInt().coerceIn(1, 10)) }
        )
    }
}