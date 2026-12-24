/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 * Modified by Chimioo (2026-12-24) under LGPL-2.1-or-later
 */

package org.fcitx.fcitx5.android.ui.main.miuix

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.entity.License
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.AddonInfo
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.Key
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.core.data.FileSource
import org.fcitx.fcitx5.android.core.data.PluginLoadFailed
import org.fcitx.fcitx5.android.core.getPunctuationConfig
import org.fcitx.fcitx5.android.core.reloadPinyinCustomPhrase
import org.fcitx.fcitx5.android.core.reloadPinyinDict
import org.fcitx.fcitx5.android.core.reloadQuickPhrase
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.UserDataManager
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.sync.SyncClipboardClient
import org.fcitx.fcitx5.android.data.phrase.PhraseManager
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntry
import org.fcitx.fcitx5.android.data.pinyin.CustomPhraseManager
import org.fcitx.fcitx5.android.data.pinyin.NetworkPinyinDictionaryUpdateScheduler
import org.fcitx.fcitx5.android.data.pinyin.PinyinDictManager
import org.fcitx.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fcitx.fcitx5.android.data.pinyin.dict.BuiltinDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fcitx.fcitx5.android.data.pinyin.dict.PinyinDictionary
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.punctuation.PunctuationManager
import org.fcitx.fcitx5.android.data.punctuation.PunctuationMapEntry
import org.fcitx.fcitx5.android.data.quickphrase.BuiltinQuickPhrase
import org.fcitx.fcitx5.android.data.quickphrase.CustomQuickPhrase
import org.fcitx.fcitx5.android.data.quickphrase.QuickPhrase
import org.fcitx.fcitx5.android.data.quickphrase.QuickPhraseData
import org.fcitx.fcitx5.android.data.quickphrase.QuickPhraseEntry
import org.fcitx.fcitx5.android.data.quickphrase.QuickPhraseManager
import org.fcitx.fcitx5.android.data.table.TableBasedInputMethod
import org.fcitx.fcitx5.android.data.table.TableManager
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeFilesManager
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.voice.VoiceEngineRegistry
import org.fcitx.fcitx5.android.learning.LearningFeature
import org.fcitx.fcitx5.android.ui.main.LicenseTextProvider
import org.fcitx.fcitx5.android.ui.main.LogActivity
import org.fcitx.fcitx5.android.ui.main.settings.KeyPreferenceUi
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.miuix.ChoiceItem
import org.fcitx.fcitx5.android.ui.main.settings.miuix.FieldSpec
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixActionButton
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixDialogState
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixIconKind
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixItem
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixMenuItem
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixPageState
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixSection
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixSettingsController
import org.fcitx.fcitx5.android.ui.main.settings.miuix.MiuixThemeCardItem
import org.fcitx.fcitx5.android.ui.main.settings.theme.CustomThemeActivity
import org.fcitx.fcitx5.android.ui.main.settings.theme.KeyboardPreviewUi
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor
import org.fcitx.fcitx5.android.utils.config.ConfigType
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.iso8601UTCDateTime
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.setupForest
import org.fcitx.fcitx5.android.utils.startActivity
import org.fcitx.fcitx5.android.utils.toast
import timber.log.Timber
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlin.math.absoluteValue
import kotlin.math.min

class MiuixSettingsCoordinator(
    private val activity: AppCompatActivity,
    private val fcitx: FcitxConnection,
) {
    val controller = MiuixSettingsController()
    private val backStack = mutableListOf<SettingsRoute>(SettingsRoute.Index)
    private val listConfigCallbacks = mutableMapOf<String, (Array<RawConfig>) -> Unit>()

    private val scope get() = activity.lifecycleScope
    private var pageDisposeAction: (() -> Unit)? = null

    /* ==================== Activity Result Launchers ==================== */

    private var pendingHprofFile: File? = null
    private val hprofLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val file = pendingHprofFile
        pendingHprofFile = null
        if (uri == null || file == null) {
            file?.delete()
            return@registerForActivityResult
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    activity.contentResolver.openOutputStream(uri)!!.use { o ->
                        file.inputStream().use { i -> i.copyTo(o) }
                    }
                }
            } catch (e: Exception) {
                activity.toast(e)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    file.delete()
                }
            }
        }
    }

    private var exportTimestamp = 0L
    private var exportV5Compat = false
    private val userDataExportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        scope.launch {
            showProgress(activity.getString(R.string.loading))
            try {
                withContext(Dispatchers.IO) {
                    val out = activity.contentResolver.openOutputStream(uri)!!
                    UserDataManager.export(out, exportTimestamp, v5Compat = exportV5Compat).getOrThrow()
                }
            } catch (e: Exception) {
                activity.toast(e)
            } finally {
                controller.dialogState = null
            }
        }
    }

    private val userDataImportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val cr = activity.contentResolver
        scope.launch {
            val name = cr.queryFileName(uri) ?: return@launch
            if (!name.endsWith(".zip")) {
                showError(activity.getString(R.string.exception_user_data_filename, name))
                return@launch
            }
            showProgress(activity.getString(R.string.loading))
            try {
                FcitxDaemon.stopFcitx()
                val metadata = withContext(Dispatchers.IO) {
                    val input = cr.openInputStream(uri)!!
                    UserDataManager.import(input).getOrThrow()
                }
                controller.dialogState = null
                AppUtil.showRestartNotification(activity)
                val exportTime = formatDateTime(metadata.exportTime)
                activity.toast(activity.getString(R.string.user_data_imported, exportTime))
                delay(400L)
                AppUtil.exit()
            } catch (e: Exception) {
                controller.dialogState = null
                FcitxDaemon.startFcitx()
                showError(e.localizedMessage ?: e.stackTraceToString())
            }
        }
    }

    private val voicePermLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        AppPrefs.getInstance().voice.isVoiceInputEnabled.setValue(granted)
        if (currentRoute is SettingsRoute.VoiceInput) {
            renderVoiceSettings()
        }
    }

    private var themeReloadCallback: (() -> Unit)? = null
    private val themeImageLauncher = activity.registerForActivityResult(CustomThemeActivity.Contract()) { result ->
        if (result == null) return@registerForActivityResult
        when (result) {
            is CustomThemeActivity.BackgroundResult.Created -> {
                ThemeManager.saveTheme(result.theme)
                if (!ThemeManager.prefs.followSystemDayNightTheme.getValue()) {
                    ThemeManager.setNormalModeTheme(result.theme)
                }
            }
            is CustomThemeActivity.BackgroundResult.Deleted -> ThemeManager.deleteTheme(result.name)
            is CustomThemeActivity.BackgroundResult.Updated -> ThemeManager.saveTheme(result.theme)
        }
        themeReloadCallback?.invoke()
    }

    private val themeImportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val cr = activity.contentResolver
        scope.launch {
            val name = cr.queryFileName(uri) ?: return@launch
            val ext = name.substringAfterLast('.')
            if (ext != "zip") {
                showError(activity.getString(R.string.exception_theme_filename, ext))
                return@launch
            }
            showProgress(activity.getString(R.string.loading))
            try {
                val (_, _, migrated) = withContext(Dispatchers.IO) {
                    val input = cr.openInputStream(uri)!!
                    ThemeFilesManager.importTheme(input).getOrThrow()
                }
                ThemeManager.refreshThemes()
                themeReloadCallback?.invoke()
                if (migrated) activity.toast(R.string.theme_migrated)
            } catch (e: Exception) {
                showError(e.localizedMessage ?: e.stackTraceToString())
            } finally {
                controller.dialogState = null
            }
        }
    }

    private var exportingTheme: Theme.Custom? = null
    private val themeExportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val exported = exportingTheme
        exportingTheme = null
        if (uri == null || exported == null) return@registerForActivityResult
        scope.launch {
            showProgress(activity.getString(R.string.loading))
            try {
                withContext(Dispatchers.IO) {
                    val out = activity.contentResolver.openOutputStream(uri)!!
                    ThemeFilesManager.exportTheme(exported, out).getOrThrow()
                }
            } catch (e: Exception) {
                activity.toast(e)
            } finally {
                controller.dialogState = null
            }
        }
    }

    private var onQuickPhraseImported: (() -> Unit)? = null
    private val quickPhraseImportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val cr = activity.contentResolver
        scope.launch {
            val fileName = cr.queryFileName(uri) ?: return@launch
            showProgress(activity.getString(R.string.loading))
            try {
                withContext(Dispatchers.IO) {
                    val stream = cr.openInputStream(uri)!!
                    QuickPhraseManager.importFromInputStream(stream, fileName).getOrThrow()
                }
                controller.dialogState = null
                onQuickPhraseImported?.invoke()
            } catch (e: Exception) {
                controller.dialogState = null
                showError(e.localizedMessage ?: e.stackTraceToString())
            }
        }
    }

    private var onPinyinDictImported: (() -> Unit)? = null
    private val pinyinDictImportLauncher = activity.registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) importPinyinDictUri(uri)
    }

    private var onTableChanged: (() -> Unit)? = null
    private val tableZipLauncher = activity.registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        scope.launch {
            showProgress(activity.getString(R.string.loading))
            try {
                withContext(Dispatchers.IO) {
                    val stream = activity.contentResolver.openInputStream(uri)!!
                    TableManager.importFromZip(stream).getOrThrow()
                }
                controller.dialogState = null
                onTableChanged?.invoke()
            } catch (e: Exception) {
                controller.dialogState = null
                showError(e.localizedMessage ?: e.stackTraceToString())
            }
        }
    }

    private var pendingTableConfUri: Uri? = null
    private var pendingTableDictUri: Uri? = null
    private val tableConfLauncher = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            pendingTableConfUri = uri
            showTableConfDictDialog()
        }
    }
    private val tableDictLauncher = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            pendingTableDictUri = uri
            showTableConfDictDialog()
        }
    }

    private var replacingTable: TableBasedInputMethod? = null
    private val tableReplaceLauncher = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = replacingTable
        replacingTable = null
        if (uri == null || target == null) return@registerForActivityResult
        scope.launch {
            showProgress(activity.getString(R.string.loading))
            try {
                val fileName = activity.contentResolver.queryFileName(uri) ?: ""
                withContext(Dispatchers.IO) {
                    val stream = activity.contentResolver.openInputStream(uri)!!
                    TableManager.replaceTableDict(target, fileName, stream).getOrThrow()
                }
                controller.dialogState = null
                onTableChanged?.invoke()
            } catch (e: Exception) {
                controller.dialogState = null
                showError(e.localizedMessage ?: e.stackTraceToString())
            }
        }
    }

    init {
        controller.onBack = ::handleBack
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                pageDisposeAction?.invoke()
                pageDisposeAction = null
            }
        })
        renderCurrentRoute()
    }

    private val currentRoute: SettingsRoute
        get() = backStack.last()

    fun navigate(route: SettingsRoute) {
        if (backStack.lastOrNull() == route) return
        pageDisposeAction?.invoke()
        pageDisposeAction = null
        backStack.add(route)
        controller.pushNewPage(route::class.simpleName ?: "page")
        renderCurrentRoute()
    }

    fun popToIndexAndNavigate(route: SettingsRoute) {
        pageDisposeAction?.invoke()
        pageDisposeAction = null
        while (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
        if (route !is SettingsRoute.Index) {
            backStack.add(route)
            controller.resetToRootAndPush(route::class.simpleName ?: "page")
        } else {
            controller.resetToRootAndPush(null)
        }
        renderCurrentRoute()
    }

    private var customBackHandler: (() -> Boolean)? = null

    fun handleBack(): Boolean {
        if (customBackHandler?.invoke() == true) {
            return true
        }
        if (backStack.size > 1) {
            pageDisposeAction?.invoke()
            pageDisposeAction = null
            customBackHandler = null
            backStack.removeAt(backStack.lastIndex)
            controller.popCurrentPage()
            renderCurrentRoute()
            return true
        }
        return false
    }

    private fun showProgress(title: String, summary: String? = null, progress: Float? = null) {
        controller.dialogState = MiuixDialogState.Progress(title, summary, progress)
    }

    private fun showError(msg: String) {
        controller.dialogState = MiuixDialogState.Confirm(
            title = activity.getString(R.string.import_error),
            summary = msg,
            confirmText = activity.getString(android.R.string.ok),
            cancelText = null,
            onDismiss = { controller.dialogState = null },
            onConfirm = { controller.dialogState = null },
        )
    }

    private fun renderCurrentRoute() {
        customBackHandler = null
        when (val r = currentRoute) {
            is SettingsRoute.Index -> renderIndex()
            is SettingsRoute.GlobalConfig -> renderFcitxConfig(
                activity.getString(R.string.global_options),
                obtain = { it.getGlobalConfig() },
                save = { api, cfg -> api.setGlobalConfig(cfg) },
            )
            is SettingsRoute.InputMethodList -> renderInputMethodList()
            is SettingsRoute.InputMethodConfig -> renderFcitxConfig(
                r.name,
                obtain = { it.getImConfig(r.uniqueName) },
                save = { api, cfg -> api.setImConfig(r.uniqueName, cfg) },
            )
            is SettingsRoute.AddonList -> renderAddonList()
            is SettingsRoute.AddonConfig -> renderFcitxConfig(
                r.name,
                obtain = { api ->
                    val raw = api.getAddonConfig(r.uniqueName)
                    if (r.uniqueName == "table") {
                        raw.findByName("desc")?.findByName("TableGlobalConfig")?.let {
                            it.subItems = (it.subItems ?: emptyArray()) + RawConfig(
                                "AndroidTable", subItems = arrayOf(
                                    RawConfig("Type", "External"),
                                    RawConfig("Description", activity.getString(R.string.manage_table_im))
                                )
                            )
                        }
                    }
                    raw
                },
                save = { api, cfg -> api.setAddonConfig(r.uniqueName, cfg) },
            )
            is SettingsRoute.Theme -> renderThemePage()
            is SettingsRoute.VirtualKeyboard -> renderSimpleManagedPage(
                R.string.virtual_keyboard, AppPrefs.getInstance().keyboard
            )
            is SettingsRoute.CandidatesWindow -> renderCandidatesSettings()
            is SettingsRoute.LearningDashboard -> renderLearningDashboard()
            is SettingsRoute.Clipboard -> renderClipboardSettings()
            is SettingsRoute.CommonPhrase -> renderCommonPhraseSettings()
            is SettingsRoute.Symbol -> renderSimpleManagedPage(
                R.string.emoji_and_symbols, AppPrefs.getInstance().symbols
            )
            is SettingsRoute.Plugin -> renderPluginPage()
            is SettingsRoute.Advanced -> renderAdvancedSettings()
            is SettingsRoute.VoiceInput -> renderVoiceSettings()
            is SettingsRoute.Developer -> renderDeveloperPage()
            is SettingsRoute.License -> renderLicensesPage()
            is SettingsRoute.About -> renderAboutPage()
            is SettingsRoute.ListConfig -> renderListConfig(r)
            is SettingsRoute.PinyinDict -> renderPinyinDict(r)
            is SettingsRoute.Punctuation -> renderPunctuationEditor(r)
            is SettingsRoute.QuickPhraseList -> renderQuickPhraseList()
            is SettingsRoute.QuickPhraseEdit -> renderQuickPhraseEdit(r)
            is SettingsRoute.TableInputMethods -> renderTableInputMethods()
            is SettingsRoute.PinyinCustomPhrase -> renderPinyinCustomPhrase()
        }
    }

    /* ==================== Index, About, Licenses, Developer, Plugin ==================== */

    private fun renderLearningDashboard() {
        val entry = LearningFeature.dashboardEntry(activity)
        val page = LearningFeature.createDashboardPage(
            context = activity,
            fcitx = fcitx,
            scope = scope,
            onBack = { handleBack() },
        )
        if (entry == null || page == null) {
            LearningFeature.openDashboard(activity)
            if (backStack.size > 1) {
                backStack.removeAt(backStack.lastIndex)
                controller.popCurrentPage()
            }
            renderCurrentRoute()
            return
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                page.onResume()
            }
        }
        activity.lifecycle.addObserver(observer)
        pageDisposeAction = {
            activity.lifecycle.removeObserver(observer)
            page.onDispose()
        }
        controller.pageState = MiuixPageState.EmbeddedView(
            title = entry.title,
            factory = { page.view },
        )
    }

    private fun renderIndex() {
        fun dest(id: String, titleRes: Int, iconRes: Int, summaryRes: Int? = null, onClick: () -> Unit) =
            MiuixItem.Arrow(
                id = id,
                title = activity.getString(titleRes),
                summary = summaryRes?.let { activity.getString(it) },
                startIconRes = iconRes,
                onClick = onClick,
            )

        controller.pageState = MiuixPageState.StandardList(
            title = activity.getString(R.string.app_name),
            showBack = false,
            overflowMenu = listOf(
                MiuixMenuItem(activity.getString(R.string.faq)) {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.faqUrl)))
                },
                MiuixMenuItem(activity.getString(R.string.developer)) {
                    navigate(SettingsRoute.Developer)
                },
                MiuixMenuItem(activity.getString(R.string.about)) {
                    navigate(SettingsRoute.About)
                },
            ),
            sections = listOf(
                MiuixSection(
                    title = "Fcitx",
                    items = listOf(
                        dest("global", R.string.global_options, R.drawable.ic_baseline_tune_24) {
                            navigate(SettingsRoute.GlobalConfig)
                        },
                        dest("im", R.string.input_methods, R.drawable.ic_baseline_language_24) {
                            navigate(SettingsRoute.InputMethodList)
                        },
                        dest("addons", R.string.addons, R.drawable.ic_baseline_extension_24) {
                            navigate(SettingsRoute.AddonList)
                        },
                    ),
                ),
                MiuixSection(
                    title = "Android",
                    items = buildList {
                        add(dest("theme", R.string.theme, R.drawable.ic_baseline_palette_24) {
                            navigate(SettingsRoute.Theme)
                        })
                        LearningFeature.dashboardEntry(activity)?.let { entry ->
                            add(
                                MiuixItem.Arrow(
                                    id = "learning_dashboard",
                                    title = entry.title,
                                    startIconRes = R.drawable.ic_baseline_auto_awesome_24,
                                    onClick = { navigate(SettingsRoute.LearningDashboard) },
                                )
                            )
                        }
                        add(dest("kb", R.string.virtual_keyboard, R.drawable.ic_baseline_keyboard_24) {
                            navigate(SettingsRoute.VirtualKeyboard)
                        })
                        add(dest("cand", R.string.candidates_window, R.drawable.ic_baseline_list_alt_24) {
                            navigate(SettingsRoute.CandidatesWindow)
                        })
                        add(dest("clb", R.string.clipboard, R.drawable.ic_clipboard) {
                            navigate(SettingsRoute.Clipboard)
                        })
                        add(dest("phrase", R.string.common_phrase, R.drawable.ic_baseline_format_quote_24) {
                            navigate(SettingsRoute.CommonPhrase)
                        })
                        add(dest("symbol", R.string.emoji_and_symbols, R.drawable.ic_baseline_emoji_symbols_24) {
                            navigate(SettingsRoute.Symbol)
                        })
                        add(dest("plugin", R.string.plugins, R.drawable.ic_baseline_android_24) {
                            navigate(SettingsRoute.Plugin)
                        })
                        add(dest("adv", R.string.advanced, R.drawable.ic_baseline_more_horiz_24) {
                            navigate(SettingsRoute.Advanced)
                        })
                        add(dest("voice", R.string.voice_input, R.drawable.ic_baseline_keyboard_voice_24) {
                            navigate(SettingsRoute.VoiceInput)
                        })
                    },
                ),
            ),
        )
    }

    private fun renderAboutPage() {
        controller.pageState = MiuixPageState.StandardList(
            title = activity.getString(R.string.about),
            sections = listOf(
                MiuixSection(
                    items = listOf(
                        MiuixItem.Arrow(
                            "modified_notice",
                            activity.getString(R.string.modified_version_notice),
                            activity.getString(R.string.modified_version_notice_summary),
                            showArrow = false,
                        ) {},
                    )
                ),
                MiuixSection(
                    items = listOf(
                        MiuixItem.Arrow(
                            "privacy",
                            activity.getString(R.string.privacy_policy),
                            activity.getString(R.string.privacy_policy_upstream_summary, Const.privacyPolicyUrl),
                        ) {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.privacyPolicyUrl)))
                        },
                        MiuixItem.Arrow(
                            "oss",
                            activity.getString(R.string.open_source_licenses),
                            activity.getString(R.string.licenses_of_third_party_libraries),
                        ) {
                            navigate(SettingsRoute.License)
                        },
                        MiuixItem.Arrow(
                            "src",
                            activity.getString(R.string.source_code),
                            "${Const.githubRepo} (${Const.sourceBranch})",
                        ) {
                            activity.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("${Const.githubRepo}/tree/${Const.sourceBranch}"))
                            )
                        },
                        MiuixItem.Arrow(
                            "upstream_src",
                            activity.getString(R.string.upstream_source_code),
                            Const.upstreamGithubRepo,
                        ) {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Const.upstreamGithubRepo)))
                        },
                        MiuixItem.Arrow("lic", activity.getString(R.string.license), Const.licenseSpdxId) {
                            showLicenseTextPage(
                                title = Const.licenseSpdxId,
                                subtitle = "GNU Lesser General Public License v2.1 or later",
                                text = LicenseTextProvider.loadText(activity, R.raw.license_lgpl_2_1),
                                onlineUrl = Const.licenseUrl,
                            )
                        },
                    )
                ),
                MiuixSection(
                    title = activity.getString(R.string.version),
                    items = listOf(
                        MiuixItem.Arrow("ver", activity.getString(R.string.current_version), Const.versionName, showArrow = false) {},
                        MiuixItem.Arrow("git", activity.getString(R.string.build_git_hash), BuildConfig.BUILD_GIT_HASH) {
                            val commit = BuildConfig.BUILD_GIT_HASH.substringBefore('-')
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("${Const.githubRepo}/commit/$commit")))
                        },
                        MiuixItem.Arrow("time", activity.getString(R.string.build_time), formatDateTime(BuildConfig.BUILD_TIME), showArrow = false) {},
                    ),
                ),
            ),
        )
    }

    private fun renderLicensesPage() {
        val title = activity.getString(R.string.license)
        controller.pageState = MiuixPageState.Loading(title)
        scope.launch {
            val libs: List<Library> = withContext(Dispatchers.IO) {
                val json = activity.resources.openRawResource(R.raw.aboutlibraries).bufferedReader().use { it.readText() }
                Libs.Builder().withJson(json).build().libraries.sortedBy {
                    if (it.tag == "native") it.uniqueId.uppercase() else it.uniqueId.lowercase()
                }
            }
            if (currentRoute !is SettingsRoute.License) return@launch
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(
                    MiuixSection(
                        title = activity.getString(R.string.bundled_licenses),
                        items = LicenseTextProvider.bundledLicenses.map { bundled ->
                            MiuixItem.Arrow(
                                id = "bundled_${bundled.spdxId}",
                                title = bundled.spdxId,
                                summary = bundled.name,
                            ) {
                                showLicenseTextPage(
                                    title = bundled.spdxId,
                                    subtitle = bundled.name,
                                    text = LicenseTextProvider.loadText(activity, bundled.rawResId),
                                    onlineUrl = bundled.url,
                                )
                            }
                        },
                    ),
                    MiuixSection(
                        title = activity.getString(R.string.licenses_of_third_party_libraries),
                        items = libs.map { lib ->
                            MiuixItem.Arrow(
                                id = lib.uniqueId,
                                title = "${lib.uniqueId}:${lib.artifactVersion}",
                                summary = lib.licenses.joinToString { l -> l.spdxId ?: l.name },
                            ) {
                                when (lib.licenses.size) {
                                    0 -> {}
                                    1 -> showLibraryLicensePage(lib, lib.licenses.first())
                                    else -> {
                                        val list = lib.licenses.toList()
                                        controller.dialogState = MiuixDialogState.SingleChoiceList(
                                            title = lib.uniqueId,
                                            items = list.mapIndexed { idx, l -> ChoiceItem(idx.toString(), l.spdxId ?: l.name) },
                                            cancelText = activity.getString(android.R.string.cancel),
                                            onDismiss = { controller.dialogState = null },
                                            onSelect = { idxStr ->
                                                controller.dialogState = null
                                                showLibraryLicensePage(lib, list[idxStr.toInt()])
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    )
                ),
            )
        }
    }

    private fun showLibraryLicensePage(lib: Library, license: License) {
        val text = buildString {
            append(LicenseTextProvider.formatLibraryHeader(lib, license))
            append(LicenseTextProvider.loadLicenseTextOrFallback(activity, license))
        }
        showLicenseTextPage(
            title = license.spdxId ?: license.name,
            subtitle = "${lib.uniqueId}:${lib.artifactVersion}",
            text = text,
            onlineUrl = license.url,
            websiteUrl = lib.website,
        )
    }

    private fun showLicenseTextPage(
        title: String,
        subtitle: String?,
        text: String,
        onlineUrl: String? = null,
        websiteUrl: String? = null,
    ) {
        val menu = buildList {
            add(MiuixMenuItem(activity.getString(R.string.copy)) {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(title, text))
                activity.toast(activity.getString(R.string.copied))
            })
            if (!onlineUrl.isNullOrBlank()) {
                add(MiuixMenuItem(activity.getString(R.string.open_online)) {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(onlineUrl)))
                })
            }
            if (!websiteUrl.isNullOrBlank()) {
                add(MiuixMenuItem(activity.getString(R.string.open_project_website)) {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(websiteUrl)))
                })
            }
        }
        controller.pushNewPage("license_text")
        controller.pageState = MiuixPageState.TextDocument(
            title = title,
            subtitle = subtitle,
            text = text,
            overflowMenu = menu,
        )
        customBackHandler = {
            customBackHandler = null
            controller.popCurrentPage()
            true
        }
    }

    private fun renderDeveloperPage() {
        val internal = AppPrefs.getInstance().internal
        fun rebuild() {
            controller.pageState = MiuixPageState.StandardList(
                title = activity.getString(R.string.developer),
                sections = listOf(
                    MiuixSection(
                        items = listOf(
                            MiuixItem.Arrow("logs", activity.getString(R.string.real_time_logs)) {
                                activity.startActivity<LogActivity>()
                            },
                            MiuixItem.Switch(
                                id = "verbose",
                                title = activity.getString(R.string.verbose_log),
                                checked = internal.verboseLog.getValue(),
                                onCheckedChange = { v ->
                                    internal.verboseLog.setValue(v)
                                    Timber.setupForest(v)
                                    FcitxDaemon.getFirstConnectionOrNull()?.runIfReady { setLogRule(v) }
                                    rebuild()
                                },
                            ),
                            MiuixItem.Switch(
                                id = "inspector",
                                title = activity.getString(R.string.editor_info_inspector),
                                checked = internal.editorInfoInspector.getValue(),
                                onCheckedChange = { v ->
                                    internal.editorInfoInspector.setValue(v)
                                    rebuild()
                                },
                            ),
                            MiuixItem.Arrow("restart", activity.getString(R.string.restart_fcitx_instance)) {
                                controller.dialogState = MiuixDialogState.Confirm(
                                    title = activity.getString(R.string.restart_fcitx_instance),
                                    summary = activity.getString(R.string.restart_fcitx_instance_confirm),
                                    confirmText = activity.getString(android.R.string.ok),
                                    cancelText = activity.getString(android.R.string.cancel),
                                    onDismiss = { controller.dialogState = null },
                                    onConfirm = {
                                        controller.dialogState = null
                                        scope.launch {
                                            FcitxDaemon.restartFcitx()
                                            activity.toast(R.string.done)
                                        }
                                    },
                                )
                            },
                            MiuixItem.Arrow("sync", activity.getString(R.string.delete_and_sync_data)) {
                                controller.dialogState = MiuixDialogState.Confirm(
                                    title = activity.getString(R.string.delete_and_sync_data),
                                    summary = activity.getString(R.string.delete_and_sync_data_message),
                                    confirmText = activity.getString(android.R.string.ok),
                                    cancelText = activity.getString(android.R.string.cancel),
                                    onDismiss = { controller.dialogState = null },
                                    onConfirm = {
                                        controller.dialogState = null
                                        scope.launch {
                                            withContext(Dispatchers.IO) { DataManager.deleteAndSync() }
                                            activity.toast(R.string.synced)
                                        }
                                    },
                                )
                            },
                            MiuixItem.Arrow("clear_clb", activity.getString(R.string.clear_clb_db)) {
                                controller.dialogState = MiuixDialogState.Confirm(
                                    title = activity.getString(R.string.clear_clb_db),
                                    summary = activity.getString(R.string.clear_clp_db_confirm),
                                    confirmText = activity.getString(android.R.string.ok),
                                    cancelText = activity.getString(android.R.string.cancel),
                                    onDismiss = { controller.dialogState = null },
                                    onConfirm = {
                                        controller.dialogState = null
                                        scope.launch {
                                            withContext(Dispatchers.IO) { ClipboardManager.nukeTable() }
                                            activity.toast(R.string.done)
                                        }
                                    },
                                )
                            },
                            MiuixItem.Arrow("hprof", activity.getString(R.string.capture_heap_dump)) {
                                val fileName = "${activity.packageName}_${iso8601UTCDateTime()}.hprof"
                                val file = activity.cacheDir.resolve(fileName)
                                pendingHprofFile = file
                                System.gc()
                                Debug.dumpHprofData(file.absolutePath)
                                hprofLauncher.launch(fileName)
                            },
                        )
                    )
                ),
            )
        }
        rebuild()
    }

    private fun renderPluginPage() {
        val title = activity.getString(R.string.plugins)
        controller.pageState = MiuixPageState.Loading(title)

        fun startPluginAbout(pkg: String) {
            val pm = activity.packageManager
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    Intent(DataManager.PLUGIN_INTENT),
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                pm.queryIntentActivities(Intent(DataManager.PLUGIN_INTENT), PackageManager.MATCH_ALL)
            }
            val match = list.firstOrNull { it.activityInfo.packageName == pkg }
            if (match != null) {
                activity.startActivity(Intent().apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    component = ComponentName(match.activityInfo.packageName, match.activityInfo.name)
                })
            } else {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    data = Uri.fromParts("package", pkg, null)
                })
            }
        }

        suspend fun loadAndDisplay() {
            if (!DataManager.synced) {
                suspendCancellableCoroutine { cont ->
                    if (DataManager.synced) cont.resumeWith(Result.success(Unit))
                    else DataManager.addOnNextSyncedCallback { cont.resumeWith(Result.success(Unit)) }
                }
            }
            if (currentRoute !is SettingsRoute.Plugin) return
            val synced = DataManager.getSyncedPluginSet()
            val detected = DataManager.detectPlugins()
            val sections = mutableListOf<MiuixSection>()
            if (synced != detected) {
                sections.add(
                    MiuixSection(
                        items = listOf(
                            MiuixItem.Arrow(
                                id = "reload",
                                title = activity.getString(R.string.plugin_needs_reload),
                                startIconRes = R.drawable.ic_baseline_info_24,
                            ) {
                                DataManager.addOnNextSyncedCallback {
                                    scope.launch { loadAndDisplay() }
                                }
                                FcitxDaemon.restartFcitx()
                            }
                        )
                    )
                )
            }
            val (loaded, failed) = synced
            if (loaded.isEmpty() && failed.isEmpty()) {
                sections.add(
                    MiuixSection(
                        items = listOf(
                            MiuixItem.Arrow("no_plugins", activity.getString(R.string.no_plugins), showArrow = false) {}
                        )
                    )
                )
            } else {
                if (loaded.isNotEmpty()) {
                    sections.add(
                        MiuixSection(
                            title = activity.getString(R.string.plugins_loaded),
                            items = loaded.map { p ->
                                MiuixItem.Arrow(p.packageName, p.name, "${p.versionName}\n${p.description}") {
                                    startPluginAbout(p.packageName)
                                }
                            },
                        )
                    )
                }
                if (failed.isNotEmpty()) {
                    sections.add(
                        MiuixSection(
                            title = activity.getString(R.string.plugins_failed),
                            items = failed.map { (pkg, reason) ->
                                val summary = when (reason) {
                                    is PluginLoadFailed.DataDescriptorParseError -> activity.getString(R.string.invalid_data_descriptor)
                                    is PluginLoadFailed.MissingDataDescriptor -> activity.getString(R.string.missing_data_descriptor)
                                    PluginLoadFailed.MissingPluginDescriptor -> activity.getString(R.string.missing_plugin_descriptor)
                                    is PluginLoadFailed.PathConflict -> {
                                        val owner = when (reason.existingSrc) {
                                            FileSource.Main -> activity.getString(R.string.main_program)
                                            is FileSource.Plugin -> reason.existingSrc.descriptor.name
                                        }
                                        activity.getString(R.string.path_conflict, reason.path, owner)
                                    }
                                    is PluginLoadFailed.PluginAPIIncompatible -> activity.getString(R.string.incompatible_api, reason.api)
                                    PluginLoadFailed.PluginDescriptorParseError -> activity.getString(R.string.invalid_plugin_descriptor)
                                }
                                MiuixItem.Arrow(pkg, pkg, summary) { startPluginAbout(pkg) }
                            },
                        )
                    )
                }
            }
            controller.pageState = MiuixPageState.StandardList(title = title, sections = sections)
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch { loadAndDisplay() }
            }
        }
        activity.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        pageDisposeAction = { activity.unregisterReceiver(receiver) }
        scope.launch { loadAndDisplay() }
    }

    /* ==================== Behavior Settings ==================== */

    private fun renderSimpleManagedPage(
        titleRes: Int,
        provider: org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider,
    ) {
        val title = activity.getString(titleRes)
        fun rebuild() {
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(
                    MiuixSection(
                        items = buildManagedPrefItems(activity, controller, provider, onRefresh = ::rebuild)
                    )
                ),
            )
        }
        pageDisposeAction = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                AppPrefs.getInstance().syncToDeviceEncryptedStorage()
            }
        }
        rebuild()
    }

    private fun renderCandidatesSettings() {
        val prefs = AppPrefs.getInstance().candidates
        val title = activity.getString(R.string.candidates_window)

        fun rebuild() {
            val baseItems = buildManagedPrefItems(
                activity,
                controller,
                prefs,
                onRefresh = ::rebuild,
            )
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = baseItems)),
            )
        }
        pageDisposeAction = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        rebuild()
    }

    private fun renderClipboardSettings() {
        val prefs = AppPrefs.getInstance().clipboard
        val title = activity.getString(R.string.clipboard)
        var testing = false

        fun rebuild() {
            val canTest = prefs.clipboardListening.getValue() && prefs.syncClipboardEnabled.getValue() && !testing
            val baseItems = buildManagedPrefItems(
                activity,
                controller,
                prefs,
                passwordKeys = setOf(prefs.syncClipboardPassword.key),
                hints = mapOf(prefs.syncClipboardServerUrl.key to "http://192.168.1.100:5033"),
                onRefresh = ::rebuild,
            )
            val testItem = MiuixItem.Arrow(
                id = "sync_test",
                title = activity.getString(R.string.sync_clipboard_test_connection),
                summary = activity.getString(R.string.sync_clipboard_test_connection_summary),
                enabled = canTest,
                onClick = {
                    val url = prefs.syncClipboardServerUrl.getValue().trim()
                    if (url.isEmpty()) {
                        controller.dialogState = MiuixDialogState.Confirm(
                            title = activity.getString(R.string.sync_clipboard_test_connection),
                            summary = activity.getString(R.string.sync_clipboard_not_configured),
                            confirmText = activity.getString(android.R.string.ok),
                            onDismiss = { controller.dialogState = null },
                            onConfirm = { controller.dialogState = null },
                        )
                        return@Arrow
                    }
                    val config = SyncClipboardClient.Config(
                        serverUrl = url,
                        username = prefs.syncClipboardUsername.getValue(),
                        password = prefs.syncClipboardPassword.getValue(),
                    )
                    testing = true
                    rebuild()
                    scope.launch {
                        val result = SyncClipboardClient.testConnection(config)
                        testing = false
                        if (currentRoute is SettingsRoute.Clipboard) {
                            rebuild()
                        }
                        val msg = result.fold(
                            onSuccess = { profile ->
                                if (profile == null) {
                                    activity.getString(R.string.sync_clipboard_test_success_empty)
                                } else {
                                    val preview = profile.text.take(80).let { if (profile.text.length > 80) "$it…" else it }
                                    activity.getString(R.string.sync_clipboard_test_success_profile, profile.type, preview)
                                }
                            },
                            onFailure = { e ->
                                activity.getString(R.string.sync_clipboard_test_failed, e.localizedMessage ?: e.javaClass.simpleName)
                            },
                        )
                        controller.dialogState = MiuixDialogState.Confirm(
                            title = activity.getString(R.string.sync_clipboard_test_connection),
                            summary = msg,
                            confirmText = activity.getString(android.R.string.ok),
                            onDismiss = { controller.dialogState = null },
                            onConfirm = { controller.dialogState = null },
                        )
                    }
                },
            )
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = baseItems + testItem)),
            )
        }
        pageDisposeAction = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        rebuild()
    }

    private fun renderCommonPhraseSettings() {
        val prefs = AppPrefs.getInstance().commonPhrase
        val title = activity.getString(R.string.common_phrase)
        var latestEntries: List<PhraseEntry> = emptyList()

        fun showAddDialog() {
            controller.dialogState = MiuixDialogState.MultiFieldInput(
                title = activity.getString(R.string.add_common_phrase),
                fields = listOf(
                    FieldSpec(activity.getString(R.string.common_phrase_text_hint), singleLine = false),
                    FieldSpec(activity.getString(R.string.clipboard_category), singleLine = true),
                ),
                cancelText = activity.getString(android.R.string.cancel),
                okText = activity.getString(android.R.string.ok),
                onDismiss = { controller.dialogState = null },
                onConfirm = { vals ->
                    controller.dialogState = null
                    val text = vals[0]
                    val cat = vals[1].trim()
                    if (text.isNotBlank()) {
                        scope.launch {
                            if (cat.isNotEmpty()) PhraseManager.addCategory(cat)
                            PhraseManager.insert(text, category = cat)
                        }
                    }
                },
            )
        }

        fun showEditDialog(entry: PhraseEntry) {
            controller.dialogState = MiuixDialogState.MultiFieldInput(
                title = activity.getString(R.string.edit_common_phrase),
                fields = listOf(
                    FieldSpec(activity.getString(R.string.common_phrase_text_hint), entry.text, singleLine = false),
                    FieldSpec(activity.getString(R.string.clipboard_category), entry.category, singleLine = true),
                ),
                cancelText = activity.getString(android.R.string.cancel),
                okText = activity.getString(android.R.string.ok),
                extraButtonText = activity.getString(if (entry.pinned) R.string.unpin else R.string.pin),
                onExtraButton = {
                    controller.dialogState = null
                    scope.launch {
                        if (entry.pinned) PhraseManager.unpin(entry.id) else PhraseManager.pin(entry.id)
                    }
                },
                deleteButtonText = activity.getString(R.string.delete),
                onDeleteButton = {
                    controller.dialogState = null
                    scope.launch { PhraseManager.delete(entry.id) }
                },
                onDismiss = { controller.dialogState = null },
                onConfirm = { vals ->
                    controller.dialogState = null
                    val newText = vals[0]
                    val newCat = vals[1].trim()
                    if (newText.isNotBlank()) {
                        scope.launch {
                            if (newText != entry.text) PhraseManager.updateText(entry.id, newText)
                            if (newCat != entry.category) PhraseManager.updateCategory(entry.id, newCat)
                        }
                    }
                },
            )
        }

        fun rebuild() {
            val prefItems = buildManagedPrefItems(activity, controller, prefs, onRefresh = ::rebuild)
            val phraseItems = listOf(
                MiuixItem.Arrow(
                    id = "add_phrase",
                    title = activity.getString(R.string.add_common_phrase),
                    startIconRes = R.drawable.ic_baseline_plus_24,
                    onClick = ::showAddDialog,
                )
            ) + latestEntries.map { entry ->
                val parts = buildList {
                    if (entry.pinned) add(activity.getString(R.string.pin))
                    if (entry.category.isNotEmpty()) add(entry.category)
                }
                MiuixItem.Arrow(
                    id = "phrase_${entry.id}",
                    title = entry.text,
                    summary = parts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                    onClick = { showEditDialog(entry) },
                )
            }
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(
                    MiuixSection(items = prefItems),
                    MiuixSection(title = activity.getString(R.string.common_phrase_list), items = phraseItems),
                ),
            )
        }

        val job = scope.launch {
            PhraseManager.entriesFlow(null).collect { list ->
                latestEntries = list
                if (currentRoute is SettingsRoute.CommonPhrase) rebuild()
            }
        }
        pageDisposeAction = {
            job.cancel()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        rebuild()
    }

    private fun renderAdvancedSettings() {
        val prefs = AppPrefs.getInstance().advanced
        val title = activity.getString(R.string.advanced)
        fun rebuild() {
            val baseItems = buildManagedPrefItems(activity, controller, prefs, onRefresh = ::rebuild)
            val extra = listOf(
                MiuixItem.Arrow("browse_data", activity.getString(R.string.browse_user_data_dir)) {
                    try {
                        activity.startActivity(buildDocumentsProviderIntent())
                    } catch (e: Exception) {
                        activity.toast(e)
                    }
                },
                MiuixItem.Arrow("export_data", activity.getString(R.string.export_user_data)) {
                    controller.dialogState = MiuixDialogState.ExportUserData(
                        title = activity.getString(R.string.export_user_data),
                        summary = activity.getString(R.string.export_v5_compat_dialog_message),
                        checkboxTitle = activity.getString(R.string.export_v5_compat_dialog_title),
                        cancelText = activity.getString(android.R.string.cancel),
                        okText = activity.getString(android.R.string.ok),
                        onDismiss = { controller.dialogState = null },
                        onConfirm = { v5Compat ->
                            controller.dialogState = null
                            exportV5Compat = v5Compat
                            scope.launch {
                                showProgress(activity.getString(R.string.loading))
                                fcitx.runOnReady { save() }
                                controller.dialogState = null
                                exportTimestamp = System.currentTimeMillis()
                                userDataExportLauncher.launch("fcitx5-android_${iso8601UTCDateTime(exportTimestamp)}.zip")
                            }
                        },
                    )
                },
                MiuixItem.Arrow("import_data", activity.getString(R.string.import_user_data)) {
                    controller.dialogState = MiuixDialogState.Confirm(
                        title = activity.getString(R.string.import_user_data),
                        summary = activity.getString(R.string.confirm_import_user_data),
                        confirmText = activity.getString(android.R.string.ok),
                        cancelText = activity.getString(android.R.string.cancel),
                        onDismiss = { controller.dialogState = null },
                        onConfirm = {
                            controller.dialogState = null
                            userDataImportLauncher.launch("application/zip")
                        },
                    )
                },
            )
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = baseItems + extra)),
            )
        }
        pageDisposeAction = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        rebuild()
    }

    private fun renderVoiceSettings() {
        val voicePrefs = AppPrefs.getInstance().voice
        val title = activity.getString(R.string.voice_input)
        val engines = VoiceEngineRegistry.listEngines()

        fun rebuild() {
            val currentId = voicePrefs.voiceEngine.getValue()
            val hiddenKeys = buildSet {
                add(voicePrefs.voiceEngine.key)
                engines.forEach { e -> if (e.id != currentId) addAll(e.preferenceKeys) }
            }
            val sections = mutableListOf<MiuixSection>()
            if (engines.isNotEmpty()) {
                val labels = engines.map { activity.getString(it.displayNameRes) }
                val idx = engines.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
                sections.add(
                    MiuixSection(
                        items = listOf(
                            MiuixItem.Dropdown(
                                id = "voice_engine",
                                title = activity.getString(R.string.voice_engine),
                                items = labels,
                                selectedIndex = idx,
                                onSelectedIndexChange = { newIdx ->
                                    engines.getOrNull(newIdx)?.let { voicePrefs.voiceEngine.setValue(it.id) }
                                    rebuild()
                                },
                            )
                        )
                    )
                )
            }
            sections.add(
                MiuixSection(
                    items = buildManagedPrefItems(
                        activity,
                        controller,
                        voicePrefs,
                        hiddenKeys = hiddenKeys,
                        onBeforeBoolChange = { key, enabled ->
                            if (key == voicePrefs.isVoiceInputEnabled.key && enabled) {
                                val granted = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                                    PackageManager.PERMISSION_GRANTED
                                if (!granted) {
                                    controller.dialogState = MiuixDialogState.Confirm(
                                        title = activity.getString(R.string.voice_permission_required),
                                        summary = activity.getString(R.string.voice_permission_required_message),
                                        confirmText = activity.getString(R.string.grant_permission),
                                        cancelText = activity.getString(android.R.string.cancel),
                                        onDismiss = {
                                            voicePrefs.isVoiceInputEnabled.setValue(false)
                                            controller.dialogState = null
                                            rebuild()
                                        },
                                        onConfirm = {
                                            controller.dialogState = null
                                            voicePermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        },
                                    )
                                    return@buildManagedPrefItems false
                                }
                            }
                            true
                        },
                        onRefresh = ::rebuild,
                    )
                )
            )
            controller.pageState = MiuixPageState.StandardList(title = title, sections = sections)
        }
        pageDisposeAction = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        rebuild()
    }

    /* ==================== Theme Page ==================== */

    private fun renderThemePage() {
        var selectedTab = 0
        var previewUi: KeyboardPreviewUi? = null
        val themeListener = ThemeManager.OnThemeChangeListener { newTheme ->
            previewUi?.setTheme(newTheme)
            if (currentRoute is SettingsRoute.Theme) {
                ThemeManager.refreshThemes()
            }
        }
        ThemeManager.addOnChangedListener(themeListener)

        fun rebuild() {
            ThemeManager.refreshThemes()
            val active = ThemeManager.activeTheme
            val followSystem = ThemeManager.prefs.followSystemDayNightTheme.getValue()
            val lightName = if (followSystem) ThemeManager.prefs.lightModeTheme.getValue().name else null
            val darkName = if (followSystem) ThemeManager.prefs.darkModeTheme.getValue().name else null
            val themes = ThemeManager.getAllThemes().map { t ->
                MiuixThemeCardItem(
                    name = t.name,
                    backgroundColor = t.backgroundColor,
                    keyBackgroundColor = t.keyBackgroundColor,
                    accentKeyBackgroundColor = t.accentKeyBackgroundColor,
                    isCustom = t is Theme.Custom,
                    isActive = t.name == active.name,
                    isLightOrDark = t.name == lightName || t.name == darkName,
                )
            }
            val configSections = listOf(
                MiuixSection(
                    items = buildManagedPrefItems(activity, controller, ThemeManager.prefs, onRefresh = ::rebuild)
                )
            )
            controller.pageState = MiuixPageState.ThemePage(
                title = activity.getString(R.string.theme),
                selectedTab = selectedTab,
                tabLabels = activity.getString(R.string.theme) to activity.getString(R.string.configure),
                newThemeLabel = activity.getString(R.string.new_theme),
                previewFactory = { ctx ->
                    KeyboardPreviewUi(ctx, ThemeManager.activeTheme).also { ui ->
                        previewUi = ui
                        ui.root.scaleX = 0.55f
                        ui.root.scaleY = 0.55f
                    }.root
                },
                previewBind = {
                    previewUi?.setTheme(ThemeManager.activeTheme)
                },
                themes = themes,
                configSections = configSections,
                onTabSelected = { tab ->
                    selectedTab = tab
                    rebuild()
                },
                onAddTheme = {
                    controller.dialogState = MiuixDialogState.ActionSheet(
                        title = activity.getString(R.string.new_theme),
                        actions = listOf(
                            MiuixMenuItem(activity.getString(R.string.choose_image)) {
                                controller.dialogState = null
                                themeImageLauncher.launch(null)
                            },
                            MiuixMenuItem(activity.getString(R.string.import_from_file)) {
                                controller.dialogState = null
                                themeImportLauncher.launch("application/zip")
                            },
                            MiuixMenuItem(activity.getString(R.string.duplicate_builtin_theme)) {
                                controller.dialogState = MiuixDialogState.SingleChoiceList(
                                    title = activity.getString(R.string.duplicate_builtin_theme).removeSuffix("…"),
                                    items = ThemeManager.BuiltinThemes.map { b ->
                                        ChoiceItem(b.name, b.name, b.backgroundColor, b.accentKeyBackgroundColor)
                                    },
                                    cancelText = activity.getString(android.R.string.cancel),
                                    onDismiss = { controller.dialogState = null },
                                    onSelect = { builtinName ->
                                        ThemeManager.BuiltinThemes.find { it.name == builtinName }?.let { b ->
                                            val newTheme = b.deriveCustomNoBackground(UUID.randomUUID().toString())
                                            ThemeManager.saveTheme(newTheme)
                                        }
                                        controller.dialogState = null
                                        rebuild()
                                    },
                                )
                            },
                        ),
                        cancelText = activity.getString(android.R.string.cancel),
                        onDismiss = { controller.dialogState = null },
                    )
                },
                onSelectTheme = { name ->
                    val theme = ThemeManager.getAllThemes().find { it.name == name } ?: return@ThemePage
                    if (ThemeManager.prefs.followSystemDayNightTheme.getValue()) {
                        controller.dialogState = MiuixDialogState.Confirm(
                            title = activity.getString(R.string.configure),
                            summary = activity.getString(R.string.theme_message_follow_system_day_night_mode_enabled),
                            confirmText = activity.getString(android.R.string.ok),
                            cancelText = activity.getString(R.string.disable_it),
                            onDismiss = {
                                ThemeManager.prefs.followSystemDayNightTheme.setValue(false)
                                ThemeManager.setNormalModeTheme(theme)
                                controller.dialogState = null
                                rebuild()
                            },
                            onConfirm = { controller.dialogState = null },
                        )
                    } else {
                        ThemeManager.setNormalModeTheme(theme)
                        rebuild()
                    }
                },
                onEditTheme = { name ->
                    val custom = ThemeManager.getAllThemes().find { it.name == name } as? Theme.Custom
                    if (custom != null) themeImageLauncher.launch(custom)
                },
                onExportTheme = { name ->
                    val custom = ThemeManager.getAllThemes().find { it.name == name } as? Theme.Custom
                    if (custom != null) {
                        exportingTheme = custom
                        themeExportLauncher.launch("${custom.name}.zip")
                    }
                },
            )
        }

        themeReloadCallback = {
            if (currentRoute is SettingsRoute.Theme) rebuild()
        }
        pageDisposeAction = {
            ThemeManager.removeOnChangedListener(themeListener)
            themeReloadCallback = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        rebuild()
    }

    /* ==================== Fcitx Config, IM List, Addon List ==================== */

    private fun renderFcitxConfig(
        title: String,
        obtain: suspend (FcitxAPI) -> RawConfig,
        save: suspend (FcitxAPI, RawConfig) -> Unit,
    ) {
        controller.pageState = MiuixPageState.Loading(title)
        val supervisorJob = SupervisorJob()
        val saveScope = CoroutineScope(supervisorJob)
        var raw: RawConfig? = null

        fun triggerSave() {
            val r = raw ?: return
            saveScope.launch {
                fcitx.runOnReady { save(this, r["cfg"]) }
            }
        }

        fun rebuild() {
            val r = raw ?: return
            val sections = buildFcitxConfigSections(
                context = activity,
                controller = controller,
                raw = r,
                navigate = ::navigate,
                registerListCallback = { key, cb -> listConfigCallbacks[key] = cb },
                onChanged = {
                    triggerSave()
                    rebuild()
                },
            )
            controller.pageState = MiuixPageState.StandardList(title = title, sections = sections)
        }

        customBackHandler = {
            showProgress(activity.getString(R.string.saving))
            scope.launch {
                supervisorJob.complete()
                supervisorJob.join()
                saveScope.cancel()
                controller.dialogState = null
                customBackHandler = null
                handleBack()
            }
            true
        }

        scope.launch {
            val loaded = fcitx.runOnReady { obtain(this) }
            raw = loaded
            if (currentRoute !is SettingsRoute.Index) {
                rebuild()
            }
        }
    }

    private fun renderInputMethodList() {
        val title = activity.getString(R.string.input_methods)
        controller.pageState = MiuixPageState.Loading(title)
        var available = emptySet<InputMethodEntry>()
        val enabled = mutableListOf<InputMethodEntry>()
        var editMode = false
        val selectedIds = mutableSetOf<String>()

        fun sync() {
            val snapshot = enabled.toList()
            fcitx.launchOnReady { f ->
                f.setEnabledIme(snapshot.map { it.uniqueName }.toTypedArray())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    SubtypeManager.syncWith(f.enabledIme())
                }
            }
        }

        fun rebuild() {
            val remaining = (available - enabled.toSet()).toList()
            val topActions = if (enabled.isNotEmpty()) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selectedIds.isNotEmpty()) {
                            enabled.removeAll { it.uniqueName in selectedIds }
                            selectedIds.clear()
                            editMode = false
                            sync()
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val items = if (enabled.isEmpty()) {
                listOf(MiuixItem.Arrow("empty", activity.getString(R.string.none), showArrow = false) {})
            } else {
                enabled.mapIndexed { idx, entry ->
                    if (editMode) {
                        MiuixItem.Checkbox(
                            id = entry.uniqueName,
                            title = entry.displayName,
                            checked = entry.uniqueName in selectedIds,
                            onCheckedChange = { c ->
                                if (c) selectedIds.add(entry.uniqueName) else selectedIds.remove(entry.uniqueName)
                                rebuild()
                            },
                        )
                    } else {
                        val acts = buildList {
                            if (idx > 0) {
                                add(MiuixActionButton(MiuixIconKind.Drawable, "Up", drawableRes = R.drawable.ic_baseline_arrow_upward_24) {
                                    enabled[idx] = enabled[idx - 1].also { enabled[idx - 1] = enabled[idx] }
                                    sync()
                                    rebuild()
                                })
                            }
                            if (idx < enabled.lastIndex) {
                                add(MiuixActionButton(MiuixIconKind.Drawable, "Down", drawableRes = R.drawable.ic_baseline_arrow_downward_24) {
                                    enabled[idx] = enabled[idx + 1].also { enabled[idx + 1] = enabled[idx] }
                                    sync()
                                    rebuild()
                                })
                            }
                        }
                        MiuixItem.Arrow(
                            id = entry.uniqueName,
                            title = entry.displayName,
                            endActions = acts,
                            onClick = { navigate(SettingsRoute.InputMethodConfig(entry.displayName, entry.uniqueName)) },
                        )
                    }
                }
            }

            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = items)),
                topActions = topActions,
                fabAction = if (!editMode && remaining.isNotEmpty()) {
                    {
                        controller.dialogState = MiuixDialogState.SingleChoiceList(
                            title = activity.getString(R.string.add),
                            items = remaining.map { ChoiceItem(it.uniqueName, it.displayName) },
                            cancelText = activity.getString(android.R.string.cancel),
                            onDismiss = { controller.dialogState = null },
                            onSelect = { uniqueName ->
                                remaining.find { it.uniqueName == uniqueName }?.let {
                                    enabled.add(it)
                                    sync()
                                }
                                controller.dialogState = null
                                rebuild()
                            },
                        )
                    }
                } else null,
            )
        }

        customBackHandler = {
            if (editMode) {
                editMode = false
                selectedIds.clear()
                rebuild()
                true
            } else false
        }

        scope.launch {
            available = fcitx.runOnReady { availableIme().toSet() }
            enabled.clear()
            enabled.addAll(fcitx.runOnReady { enabledIme().toList() })
            if (currentRoute is SettingsRoute.InputMethodList) rebuild()
        }
    }

    private fun renderAddonList() {
        val title = activity.getString(R.string.addons)
        controller.pageState = MiuixPageState.Loading(title)
        val addons = mutableListOf<AddonInfo>()
        val displayNames = mutableMapOf<String, String>()

        fun pushState() {
            val ids = addons.map { it.uniqueName }.toTypedArray()
            val states = addons.map { it.enabled }.toBooleanArray()
            fcitx.launchOnReady { it.setAddonState(ids, states) }
        }

        fun rebuild() {
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(
                    MiuixSection(
                        items = addons.mapIndexed { idx, entry ->
                            val canCfg = entry.isConfigurable && entry.enabled && entry.uniqueName != "clipboard"
                            MiuixItem.Checkbox(
                                id = entry.uniqueName,
                                title = entry.displayName,
                                checked = entry.enabled,
                                enabled = entry.uniqueName != "androidfrontend",
                                endActions = if (canCfg) {
                                    listOf(
                                        MiuixActionButton(MiuixIconKind.Settings, activity.getString(R.string.configure)) {
                                            navigate(SettingsRoute.AddonConfig(entry.displayName, entry.uniqueName))
                                        }
                                    )
                                } else emptyList(),
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        addons[idx] = entry.copy(enabled = true)
                                        pushState()
                                        rebuild()
                                    } else {
                                        val deps = fcitx.runImmediately { getAddonReverseDependencies(entry.uniqueName) }
                                        fun filterDep(t: FcitxAPI.AddonDep) = deps.mapNotNull {
                                            it.takeIf { x -> x.second == t }?.first?.let { u -> u to (displayNames[u] ?: u) }
                                        }
                                        val req = filterDep(FcitxAPI.AddonDep.Required)
                                        val opt = filterDep(FcitxAPI.AddonDep.Optional)
                                        val reqU = req.map { it.first }.toSet()
                                        val reqStr = req.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.second }
                                            ?.let { activity.getString(R.string.disable_addon_warn_dep, it) }
                                        val optStr = opt.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.second }
                                            ?.let { activity.getString(R.string.disable_addon_warn_optdep, it) }

                                        if (reqStr != null || optStr != null) {
                                            val msg = buildString {
                                                appendLine(activity.getString(R.string.disable_addon_warn_name, entry.displayName))
                                                reqStr?.let { append("- "); appendLine(it) }
                                                optStr?.let { append("- "); appendLine(it) }
                                                appendLine(activity.getString(R.string.disable_addon_warn_confirm))
                                            }
                                            controller.dialogState = MiuixDialogState.Confirm(
                                                title = activity.getString(R.string.disable_addon_warn_title),
                                                summary = msg,
                                                confirmText = activity.getString(android.R.string.ok),
                                                cancelText = activity.getString(android.R.string.cancel),
                                                onDismiss = { controller.dialogState = null },
                                                onConfirm = {
                                                    for (i in addons.indices) {
                                                        if (addons[i].uniqueName in reqU || addons[i].uniqueName == entry.uniqueName) {
                                                            addons[i] = addons[i].copy(enabled = false)
                                                        }
                                                    }
                                                    pushState()
                                                    controller.dialogState = null
                                                    rebuild()
                                                },
                                            )
                                        } else {
                                            addons[idx] = entry.copy(enabled = false)
                                            pushState()
                                            rebuild()
                                        }
                                    }
                                },
                            )
                        }
                    )
                ),
            )
        }

        scope.launch {
            val loaded = fcitx.runOnReady { addons().sortedBy { it.uniqueName } }
            addons.clear()
            addons.addAll(loaded)
            loaded.forEach { displayNames[it.uniqueName] = it.displayName }
            if (currentRoute is SettingsRoute.AddonList) rebuild()
        }
    }

    /* ==================== External Screens ==================== */

    private fun renderListConfig(route: SettingsRoute.ListConfig) {
        val desc = route.desc
        val title = desc.description ?: desc.name
        val items = (route.cfg.subItems?.map { it.value } ?: emptyList()).toMutableList()
        val subtype = when (desc) {
            is ConfigDescriptor.ConfigEnumList -> ConfigType.TyEnum
            is ConfigDescriptor.ConfigList -> (desc.ty as ConfigType.TyList).subtype
            else -> ConfigType.TyString
        }
        var editMode = false
        val selected = mutableSetOf<Int>()

        fun displayVal(raw: String): String = when (desc) {
            is ConfigDescriptor.ConfigEnumList -> {
                val i = desc.entries.indexOf(raw)
                if (i >= 0) desc.entriesI18n?.getOrNull(i) ?: raw else raw
            }
            else -> if (subtype == ConfigType.TyKey) Key.parse(raw).localizedString else raw
        }

        fun commitAndPop() {
            val result = items.mapIndexed { i, v -> RawConfig(i.toString(), v) }.toTypedArray()
            listConfigCallbacks.remove(desc.name)?.invoke(result)
            customBackHandler = null
            handleBack()
        }

        fun openEdit(idx: Int?, rebuild: () -> Unit) {
            val cur = idx?.let { items.getOrNull(it) } ?: ""
            if (idx == null && desc is ConfigDescriptor.ConfigEnumList) {
                val remaining = desc.entries.filter { it !in items }
                controller.dialogState = MiuixDialogState.SingleChoiceList(
                    title = activity.getString(R.string.add),
                    items = remaining.map { e ->
                        val i = desc.entries.indexOf(e)
                        ChoiceItem(e, if (i >= 0) desc.entriesI18n?.getOrNull(i) ?: e else e)
                    },
                    cancelText = activity.getString(android.R.string.cancel),
                    onDismiss = { controller.dialogState = null },
                    onSelect = { chosen ->
                        items.add(chosen)
                        controller.dialogState = null
                        rebuild()
                    },
                )
                return
            }
            if (idx == null && subtype == ConfigType.TyBool) {
                controller.dialogState = MiuixDialogState.SingleChoiceList(
                    title = activity.getString(R.string.add),
                    items = listOf(ChoiceItem("True", "True"), ChoiceItem("False", "False")),
                    cancelText = activity.getString(android.R.string.cancel),
                    onDismiss = { controller.dialogState = null },
                    onSelect = { chosen ->
                        items.add(chosen)
                        controller.dialogState = null
                        rebuild()
                    },
                )
                return
            }
            if (subtype == ConfigType.TyKey) {
                var keyUi: KeyPreferenceUi? = null
                controller.dialogState = MiuixDialogState.AndroidViewDialog(
                    title = activity.getString(if (idx == null) R.string.add else R.string.edit),
                    viewFactory = { ctx ->
                        KeyPreferenceUi(ctx).apply {
                            setKey(Key.parse(cur))
                            keyUi = this
                        }.root
                    },
                    cancelText = activity.getString(android.R.string.cancel),
                    okText = activity.getString(android.R.string.ok),
                    onDismiss = { controller.dialogState = null },
                    onConfirm = {
                        val k = keyUi?.lastKey ?: Key.None
                        if (idx == null) {
                            if (k.sym != Key.None.sym) items.add(k.portableString)
                        } else {
                            if (k.sym == Key.None.sym) items.removeAt(idx) else items[idx] = k.portableString
                        }
                        controller.dialogState = null
                        rebuild()
                    },
                )
                return
            }
            controller.dialogState = MiuixDialogState.TextInput(
                title = activity.getString(if (idx == null) R.string.add else R.string.edit),
                initialValue = cur,
                isNumber = subtype == ConfigType.TyInt,
                cancelText = activity.getString(android.R.string.cancel),
                okText = activity.getString(android.R.string.ok),
                validator = if (subtype == ConfigType.TyInt) {
                    { if (it.trim().toIntOrNull() == null) activity.getString(R.string.invalid_value) else null }
                } else null,
                onDismiss = { controller.dialogState = null },
                onConfirm = { v ->
                    if (idx == null) items.add(v.trim()) else items[idx] = v.trim()
                    controller.dialogState = null
                    rebuild()
                },
            )
        }

        fun rebuild() {
            val topActions = if (items.isNotEmpty()) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            selected.sortedDescending().forEach { items.removeAt(it) }
                            selected.clear()
                            editMode = false
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = if (items.isEmpty()) {
                listOf(MiuixItem.Arrow("none", activity.getString(R.string.none), showArrow = false) {})
            } else {
                items.mapIndexed { idx, value ->
                    if (editMode) {
                        MiuixItem.Checkbox(
                            id = "item_$idx",
                            title = displayVal(value),
                            checked = idx in selected,
                            onCheckedChange = { c ->
                                if (c) selected.add(idx) else selected.remove(idx)
                                rebuild()
                            },
                        )
                    } else {
                        val acts = buildList {
                            if (idx > 0) {
                                add(MiuixActionButton(MiuixIconKind.Drawable, "Up", drawableRes = R.drawable.ic_baseline_arrow_upward_24) {
                                    items[idx] = items[idx - 1].also { items[idx - 1] = items[idx] }
                                    rebuild()
                                })
                            }
                            if (idx < items.lastIndex) {
                                add(MiuixActionButton(MiuixIconKind.Drawable, "Down", drawableRes = R.drawable.ic_baseline_arrow_downward_24) {
                                    items[idx] = items[idx + 1].also { items[idx + 1] = items[idx] }
                                    rebuild()
                                })
                            }
                        }
                        MiuixItem.Arrow(
                            id = "item_$idx",
                            title = displayVal(value),
                            endActions = acts,
                            showArrow = desc !is ConfigDescriptor.ConfigEnumList && subtype != ConfigType.TyBool,
                            onClick = {
                                if (desc !is ConfigDescriptor.ConfigEnumList && subtype != ConfigType.TyBool) {
                                    openEdit(idx, ::rebuild)
                                }
                            },
                        )
                    }
                }
            }
            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) ({ openEdit(null, ::rebuild) }) else null,
            )
        }

        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else {
                commitAndPop()
                true
            }
        }
        rebuild()
    }

    private fun renderPunctuationEditor(route: SettingsRoute.Punctuation) {
        val lang = route.lang ?: "zh_CN"
        controller.pageState = MiuixPageState.Loading(route.title)
        var keyDesc = "Key"
        var mappingDesc = "Mapping"
        var altMappingDesc = "Alt Mapping"
        val entries = mutableListOf<PunctuationMapEntry>()
        var dirty = false
        var editMode = false
        val selected = mutableSetOf<Int>()

        fun saveIfNeeded() {
            if (!dirty) return
            dirty = false
            val snapshot = entries.toList()
            fcitx.launchOnReady { PunctuationManager.save(it, lang, snapshot) }
        }

        fun openDialog(idx: Int?, rebuild: () -> Unit) {
            val cur = idx?.let { entries.getOrNull(it) }
            controller.dialogState = MiuixDialogState.MultiFieldInput(
                title = activity.getString(if (cur != null) R.string.edit else R.string.add),
                fields = listOf(
                    FieldSpec(keyDesc, cur?.key ?: ""),
                    FieldSpec(mappingDesc, cur?.mapping ?: ""),
                    FieldSpec(altMappingDesc, cur?.altMapping ?: ""),
                ),
                cancelText = activity.getString(android.R.string.cancel),
                okText = activity.getString(android.R.string.ok),
                validator = { vals ->
                    if (vals[0].isBlank()) activity.getString(R.string._cannot_be_empty, keyDesc) else null
                },
                onDismiss = { controller.dialogState = null },
                onConfirm = { vals ->
                    val newEntry = PunctuationMapEntry(vals[0].trim(), vals[1], vals[2])
                    if (idx != null) entries[idx] = newEntry else entries.add(newEntry)
                    dirty = true
                    controller.dialogState = null
                    rebuild()
                },
            )
        }

        fun rebuild() {
            val topActions = if (entries.isNotEmpty()) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            selected.sortedDescending().forEach { entries.removeAt(it) }
                            selected.clear()
                            editMode = false
                            dirty = true
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = entries.mapIndexed { idx, e ->
                val label = "${e.key}\u2003→\u2003${e.mapping} ${e.altMapping}"
                if (editMode) {
                    MiuixItem.Checkbox(
                        id = "p_$idx",
                        title = label,
                        checked = idx in selected,
                        onCheckedChange = { c ->
                            if (c) selected.add(idx) else selected.remove(idx)
                            rebuild()
                        },
                    )
                } else {
                    val acts = buildList {
                        if (idx > 0) {
                            add(MiuixActionButton(MiuixIconKind.Drawable, "Up", drawableRes = R.drawable.ic_baseline_arrow_upward_24) {
                                entries[idx] = entries[idx - 1].also { entries[idx - 1] = entries[idx] }
                                dirty = true
                                rebuild()
                            })
                        }
                        if (idx < entries.lastIndex) {
                            add(MiuixActionButton(MiuixIconKind.Drawable, "Down", drawableRes = R.drawable.ic_baseline_arrow_downward_24) {
                                entries[idx] = entries[idx + 1].also { entries[idx + 1] = entries[idx] }
                                dirty = true
                                rebuild()
                            })
                        }
                    }
                    MiuixItem.Arrow("p_$idx", label, endActions = acts) { openDialog(idx, ::rebuild) }
                }
            }
            controller.pageState = MiuixPageState.StandardList(
                title = route.title,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) ({ openDialog(null, ::rebuild) }) else null,
            )
        }

        pageDisposeAction = { saveIfNeeded() }
        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else false
        }

        scope.launch {
            val raw = fcitx.runOnReady { getPunctuationConfig(lang) }
            raw["desc"][PunctuationManager.MAP_ENTRY_CONFIG].subItems?.forEach {
                val d = it["Description"].value
                when (it.name) {
                    PunctuationManager.KEY -> keyDesc = d
                    PunctuationManager.MAPPING -> mappingDesc = d
                    PunctuationManager.ALT_MAPPING -> altMappingDesc = d
                }
            }
            entries.clear()
            entries.addAll(PunctuationManager.parseRawConfig(raw))
            if (currentRoute is SettingsRoute.Punctuation) rebuild()
        }
    }

    private fun renderQuickPhraseList() {
        val title = activity.getString(R.string.quickphrase_editor)
        val entries = mutableListOf<QuickPhrase>()
        var dirty = false
        var editMode = false
        val selected = mutableSetOf<String>()

        fun reload() {
            entries.clear()
            entries.addAll(QuickPhraseManager.listQuickPhrase())
        }

        fun rebuild() {
            reload()
            val topActions = if (entries.any { it is CustomQuickPhrase }) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            entries.filter { it is CustomQuickPhrase && it.name in selected }.forEach { it.file.delete() }
                            selected.clear()
                            editMode = false
                            dirty = true
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = entries.map { entry ->
                if (editMode && entry is CustomQuickPhrase) {
                    MiuixItem.Checkbox(
                        id = entry.name,
                        title = entry.name,
                        checked = entry.name in selected,
                        onCheckedChange = { c ->
                            if (c) selected.add(entry.name) else selected.remove(entry.name)
                            rebuild()
                        },
                    )
                } else {
                    MiuixItem.Checkbox(
                        id = entry.name,
                        title = entry.name,
                        checked = entry.isEnabled,
                        endActions = if (entry.isEnabled) {
                            listOf(
                                MiuixActionButton(MiuixIconKind.Settings, activity.getString(R.string.edit)) {
                                    if (entry is BuiltinQuickPhrase && entry.override != null) {
                                        controller.dialogState = MiuixDialogState.ActionSheet(
                                            title = entry.name,
                                            actions = listOf(
                                                MiuixMenuItem(activity.getString(R.string.edit)) {
                                                    controller.dialogState = null
                                                    dirty = true
                                                    navigate(SettingsRoute.QuickPhraseEdit(entry))
                                                },
                                                MiuixMenuItem(activity.getString(R.string.reset)) {
                                                    entry.deleteOverride()
                                                    dirty = true
                                                    controller.dialogState = null
                                                    rebuild()
                                                },
                                            ),
                                            cancelText = activity.getString(android.R.string.cancel),
                                            onDismiss = { controller.dialogState = null },
                                        )
                                    } else {
                                        dirty = true
                                        navigate(SettingsRoute.QuickPhraseEdit(entry))
                                    }
                                }
                            )
                        } else emptyList(),
                        onCheckedChange = { c ->
                            if (c) entry.enable() else entry.disable()
                            dirty = true
                            rebuild()
                        },
                    )
                }
            }

            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) {
                    {
                        controller.dialogState = MiuixDialogState.ActionSheet(
                            title = activity.getString(R.string.add),
                            actions = listOf(
                                MiuixMenuItem(activity.getString(R.string.create_new)) {
                                    controller.dialogState = MiuixDialogState.TextInput(
                                        title = activity.getString(R.string.create_new),
                                        initialValue = "",
                                        hint = activity.getString(R.string.name),
                                        cancelText = activity.getString(android.R.string.cancel),
                                        okText = activity.getString(android.R.string.ok),
                                        validator = {
                                            if (it.isBlank()) activity.getString(R.string._cannot_be_empty, activity.getString(R.string.name)) else null
                                        },
                                        onDismiss = { controller.dialogState = null },
                                        onConfirm = { name ->
                                            val created = QuickPhraseManager.newEmpty(name.trim())
                                            dirty = true
                                            controller.dialogState = null
                                            navigate(SettingsRoute.QuickPhraseEdit(created))
                                        },
                                    )
                                },
                                MiuixMenuItem(activity.getString(R.string.import_from_file)) {
                                    controller.dialogState = null
                                    quickPhraseImportLauncher.launch("*/*")
                                },
                            ),
                            cancelText = activity.getString(android.R.string.cancel),
                            onDismiss = { controller.dialogState = null },
                        )
                    }
                } else null,
            )
        }

        onQuickPhraseImported = {
            dirty = true
            if (currentRoute is SettingsRoute.QuickPhraseList) rebuild()
        }
        pageDisposeAction = {
            onQuickPhraseImported = null
            if (dirty) fcitx.launchOnReady { it.reloadQuickPhrase() }
        }
        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else false
        }
        rebuild()
    }

    private fun renderQuickPhraseEdit(route: SettingsRoute.QuickPhraseEdit) {
        val qp = route.param.quickPhrase
        controller.pageState = MiuixPageState.Loading(qp.name)
        val entries = mutableListOf<QuickPhraseEntry>()
        var dirty = false
        var editMode = false
        val selected = mutableSetOf<Int>()

        fun saveIfNeeded() {
            if (!dirty) return
            dirty = false
            val data = QuickPhraseData(entries.toList())
            scope.launch {
                withContext(Dispatchers.IO) { qp.saveData(data) }
                fcitx.launchOnReady { it.reloadQuickPhrase() }
            }
        }

        fun openDialog(idx: Int?, rebuild: () -> Unit) {
            val cur = idx?.let { entries.getOrNull(it) }
            controller.dialogState = MiuixDialogState.MultiFieldInput(
                title = activity.getString(if (cur != null) R.string.edit else R.string.add),
                fields = listOf(
                    FieldSpec(activity.getString(R.string.quickphrase_keyword), cur?.keyword ?: ""),
                    FieldSpec(activity.getString(R.string.quickphrase_phrase), cur?.phrase ?: "", singleLine = false),
                ),
                cancelText = activity.getString(android.R.string.cancel),
                okText = activity.getString(android.R.string.ok),
                validator = { vals ->
                    when {
                        vals[0].trim().isBlank() -> activity.getString(R.string._cannot_be_empty, activity.getString(R.string.quickphrase_keyword))
                        vals[1].isEmpty() -> activity.getString(R.string._cannot_be_empty, activity.getString(R.string.quickphrase_phrase))
                        else -> null
                    }
                },
                onDismiss = { controller.dialogState = null },
                onConfirm = { vals ->
                    val e = QuickPhraseEntry(vals[0].trim(), vals[1])
                    if (idx != null) entries[idx] = e else entries.add(e)
                    dirty = true
                    controller.dialogState = null
                    rebuild()
                },
            )
        }

        fun rebuild() {
            val topActions = if (entries.isNotEmpty()) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            selected.sortedDescending().forEach { entries.removeAt(it) }
                            selected.clear()
                            editMode = false
                            dirty = true
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = entries.mapIndexed { idx, e ->
                val label = "${e.keyword} → ${e.phrase.replace("\n", "\\n")}"
                if (editMode) {
                    MiuixItem.Checkbox(
                        id = "qp_$idx",
                        title = label,
                        checked = idx in selected,
                        onCheckedChange = { c ->
                            if (c) selected.add(idx) else selected.remove(idx)
                            rebuild()
                        },
                    )
                } else {
                    MiuixItem.Arrow("qp_$idx", label) { openDialog(idx, ::rebuild) }
                }
            }
            controller.pageState = MiuixPageState.StandardList(
                title = qp.name,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) ({ openDialog(null, ::rebuild) }) else null,
            )
        }

        pageDisposeAction = { saveIfNeeded() }
        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else false
        }
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { qp.loadData() }
            entries.clear()
            entries.addAll(loaded)
            if (currentRoute is SettingsRoute.QuickPhraseEdit) rebuild()
        }
    }

    private fun renderPinyinCustomPhrase() {
        var screenTitle = "Manage Custom Phrase"
        var keyLabel = "Key"
        var orderLabel = "Order"
        var phraseLabel = "Phrase"
        val entries = (CustomPhraseManager.load() ?: emptyArray()).toMutableList()
        var dirty = false
        var editMode = false
        val selected = mutableSetOf<Int>()

        fun saveIfNeeded() {
            if (!dirty) return
            dirty = false
            val snapshot = entries.toTypedArray()
            scope.launch {
                withContext(Dispatchers.IO) { CustomPhraseManager.save(snapshot) }
                fcitx.launchOnReady { it.reloadPinyinCustomPhrase() }
            }
        }

        fun formatPhrase(x: PinyinCustomPhrase): String {
            val s = x.serialize()
            val firstLF = s.indexOf('\n')
            val end = min(if (firstLF > 0) firstLF else s.length, 24)
            return if (end == s.length) s else s.take(end) + "…"
        }

        fun openDialog(idx: Int?, rebuild: () -> Unit) {
            val cur = idx?.let { entries.getOrNull(it) }
            controller.dialogState = MiuixDialogState.MultiFieldInput(
                title = activity.getString(if (cur != null) R.string.edit else R.string.add),
                fields = listOf(
                    FieldSpec(keyLabel, cur?.key ?: "", filterLettersOnly = true),
                    FieldSpec(orderLabel, (cur?.order?.absoluteValue ?: 1).toString(), isNumber = true),
                    FieldSpec(phraseLabel, cur?.value ?: "", singleLine = false),
                ),
                cancelText = activity.getString(android.R.string.cancel),
                okText = activity.getString(android.R.string.ok),
                validator = { vals ->
                    when {
                        vals[0].trim().isBlank() -> activity.getString(R.string._cannot_be_empty, keyLabel)
                        vals[1].trim().toIntOrNull() == null -> activity.getString(R.string.invalid_value)
                        vals[2].isEmpty() -> activity.getString(R.string._cannot_be_empty, phraseLabel)
                        else -> null
                    }
                },
                onDismiss = { controller.dialogState = null },
                onConfirm = { vals ->
                    val k = vals[0].trim()
                    val o = vals[1].trim().toInt()
                    val enabled = cur?.enabled ?: true
                    val signedOrder = if (enabled) o.absoluteValue else -o.absoluteValue
                    val newEntry = PinyinCustomPhrase(k, signedOrder, vals[2])
                    if (idx != null) entries[idx] = newEntry else entries.add(newEntry)
                    dirty = true
                    controller.dialogState = null
                    rebuild()
                },
            )
        }

        fun rebuild() {
            val topActions = if (entries.isNotEmpty()) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            selected.sortedDescending().forEach { entries.removeAt(it) }
                            selected.clear()
                            editMode = false
                            dirty = true
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = entries.mapIndexed { idx, e ->
                if (editMode) {
                    MiuixItem.Checkbox(
                        id = "cp_$idx",
                        title = formatPhrase(e),
                        checked = idx in selected,
                        onCheckedChange = { c ->
                            if (c) selected.add(idx) else selected.remove(idx)
                            rebuild()
                        },
                    )
                } else {
                    val acts = buildList {
                        add(MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            openDialog(idx, ::rebuild)
                        })
                        if (idx > 0) {
                            add(MiuixActionButton(MiuixIconKind.Drawable, "Up", drawableRes = R.drawable.ic_baseline_arrow_upward_24) {
                                entries[idx] = entries[idx - 1].also { entries[idx - 1] = entries[idx] }
                                dirty = true
                                rebuild()
                            })
                        }
                        if (idx < entries.lastIndex) {
                            add(MiuixActionButton(MiuixIconKind.Drawable, "Down", drawableRes = R.drawable.ic_baseline_arrow_downward_24) {
                                entries[idx] = entries[idx + 1].also { entries[idx + 1] = entries[idx] }
                                dirty = true
                                rebuild()
                            })
                        }
                    }
                    MiuixItem.Checkbox(
                        id = "cp_$idx",
                        title = formatPhrase(e),
                        checked = e.enabled,
                        endActions = acts,
                        onCheckedChange = { c ->
                            entries[idx] = e.copyEnabled(c)
                            dirty = true
                            rebuild()
                        },
                    )
                }
            }
            controller.pageState = MiuixPageState.StandardList(
                title = screenTitle,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) ({ openDialog(null, ::rebuild) }) else null,
            )
        }

        pageDisposeAction = { saveIfNeeded() }
        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else false
        }
        rebuild()
        scope.launch {
            fcitx.runOnReady {
                screenTitle = translate("Manage Custom Phrase", "fcitx5-chinese-addons")
                keyLabel = translate("Key", "fcitx5-chinese-addons")
                orderLabel = translate("Order", "fcitx5-chinese-addons")
                phraseLabel = translate("Phrase", "fcitx5-chinese-addons")
            }
            if (currentRoute is SettingsRoute.PinyinCustomPhrase) rebuild()
        }
    }

    private var pinyinDictDirty = false
    private var pinyinDictRefresh: (() -> Unit)? = null

    private fun importPinyinDictUri(uri: Uri) {
        val cr = activity.contentResolver
        scope.launch {
            val fileName = cr.queryFileName(uri) ?: return@launch
            showProgress(activity.getString(R.string.loading))
            try {
                withContext(Dispatchers.IO) {
                    val stream = cr.openInputStream(uri)!!
                    PinyinDictManager.importFromInputStream(stream, fileName).getOrThrow()
                }
                controller.dialogState = null
                pinyinDictDirty = true
                pinyinDictRefresh?.invoke()
            } catch (e: Exception) {
                controller.dialogState = null
                showError(e.localizedMessage ?: e.stackTraceToString())
            }
        }
    }

    private fun renderPinyinDict(route: SettingsRoute.PinyinDict) {
        val title = activity.getString(R.string.pinyin_dict)
        pinyinDictDirty = false
        var editMode = false
        val selected = mutableSetOf<String>()
        val intervals = listOf(1, 7, 21, 30)
        val intervalLabels = listOf(
            activity.getString(R.string.update_interval_daily),
            activity.getString(R.string.update_interval_weekly),
            activity.getString(R.string.update_interval_three_weeks),
            activity.getString(R.string.update_interval_monthly),
        )

        fun rebuild() {
            val entries = PinyinDictManager.listDictionaries()
            val networkDicts = PinyinDictManager.listNetworkDictionaries().associateBy { it.name }

            val topActions = if (entries.any { it !is BuiltinDictionary }) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            entries.filter { it !is BuiltinDictionary && it.name in selected }.forEach { d ->
                                d.file.delete()
                                PinyinDictManager.removeNetworkDictionary(d.name)
                            }
                            selected.clear()
                            editMode = false
                            pinyinDictDirty = true
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = entries.map { entry ->
                val netDict = networkDicts[entry.name]
                val detail = netDict?.let {
                    val nextUpdate = PinyinDictManager.nextNetworkDictionaryUpdateTime(it)
                    val label = activity.getString(R.string.network_dict_label)
                    if (nextUpdate != null) {
                        val dateStr = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(nextUpdate))
                        activity.getString(R.string.network_dict_next_update, label, dateStr)
                    } else label
                }
                if (editMode && entry !is BuiltinDictionary) {
                    MiuixItem.Checkbox(
                        id = entry.name,
                        title = entry.name,
                        summary = detail,
                        checked = entry.name in selected,
                        onCheckedChange = { c ->
                            if (c) selected.add(entry.name) else selected.remove(entry.name)
                            rebuild()
                        },
                    )
                } else {
                    val isLibIme = entry is LibIMEDictionary
                    MiuixItem.Checkbox(
                        id = entry.name,
                        title = entry.name,
                        summary = detail,
                        checked = if (isLibIme) entry.isEnabled else true,
                        enabled = isLibIme,
                        endActions = if (netDict != null) {
                            listOf(
                                MiuixActionButton(MiuixIconKind.Settings, activity.getString(R.string.edit_network_dict)) {
                                    val file = PinyinDictManager.getNetworkDictionaryFile(netDict)
                                    val sizeStr = file?.let { Formatter.formatFileSize(activity, it.length()) } ?: "-"
                                    controller.dialogState = MiuixDialogState.NetworkDictDialog(
                                        title = netDict.name,
                                        summary = "${netDict.url}\n$sizeStr",
                                        initialUrl = netDict.url,
                                        showUrlField = true,
                                        intervalLabels = intervalLabels,
                                        intervalIndex = intervals.indexOf(netDict.intervalDays).coerceAtLeast(0),
                                        wifiOnly = netDict.wifiOnly,
                                        intervalTitle = activity.getString(R.string.network_dict_update_frequency),
                                        wifiOnlyTitle = activity.getString(R.string.update_over_wifi_only),
                                        cancelText = activity.getString(android.R.string.cancel),
                                        okText = activity.getString(android.R.string.ok),
                                        onDismiss = { controller.dialogState = null },
                                        onConfirm = { newUrl, idx, wifiOnly ->
                                            PinyinDictManager.updateNetworkDictionaryConfig(
                                                netDict.name, newUrl, intervals[idx], wifiOnly
                                            )
                                            NetworkPinyinDictionaryUpdateScheduler.updateSchedule(activity)
                                            controller.dialogState = null
                                            rebuild()
                                        },
                                    )
                                }
                            )
                        } else emptyList(),
                        onCheckedChange = { c ->
                            if (isLibIme) {
                                if (c) entry.enable() else entry.disable()
                                pinyinDictDirty = true
                                rebuild()
                            }
                        },
                    )
                }
            }

            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) {
                    {
                        controller.dialogState = MiuixDialogState.ActionSheet(
                            title = activity.getString(R.string.add),
                            actions = listOf(
                                MiuixMenuItem(activity.getString(R.string.import_from_file)) {
                                    controller.dialogState = null
                                    pinyinDictImportLauncher.launch("*/*")
                                },
                                MiuixMenuItem(activity.getString(R.string.add_network_dict)) {
                                    controller.dialogState = MiuixDialogState.NetworkDictDialog(
                                        title = activity.getString(R.string.add_network_dict),
                                        initialUrl = "",
                                        showUrlField = true,
                                        intervalLabels = intervalLabels,
                                        intervalIndex = 0,
                                        wifiOnly = true,
                                        intervalTitle = activity.getString(R.string.network_dict_update_frequency),
                                        wifiOnlyTitle = activity.getString(R.string.update_over_wifi_only),
                                        cancelText = activity.getString(android.R.string.cancel),
                                        okText = activity.getString(android.R.string.ok),
                                        onDismiss = { controller.dialogState = null },
                                        onConfirm = { url, idx, wifiOnly ->
                                            controller.dialogState = null
                                            scope.launch {
                                                showProgress(activity.getString(R.string.loading))
                                                try {
                                                    val pending = withContext(Dispatchers.IO) {
                                                        PinyinDictManager.downloadNetworkDictionaryForImport(url).getOrThrow()
                                                    }
                                                    withContext(Dispatchers.IO) {
                                                        PinyinDictManager.importDownloadedNetworkDictionary(
                                                            pending, url, intervals[idx], wifiOnly
                                                        ).getOrThrow()
                                                    }
                                                    NetworkPinyinDictionaryUpdateScheduler.updateSchedule(activity)
                                                    controller.dialogState = null
                                                    pinyinDictDirty = true
                                                    rebuild()
                                                } catch (e: Exception) {
                                                    controller.dialogState = null
                                                    showError(e.localizedMessage ?: e.stackTraceToString())
                                                }
                                            }
                                        },
                                    )
                                },
                            ),
                            cancelText = activity.getString(android.R.string.cancel),
                            onDismiss = { controller.dialogState = null },
                        )
                    }
                } else null,
            )
        }

        pinyinDictRefresh = { if (currentRoute is SettingsRoute.PinyinDict) rebuild() }
        pageDisposeAction = {
            pinyinDictRefresh = null
            if (pinyinDictDirty) fcitx.launchOnReady { it.reloadPinyinDict() }
        }
        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else false
        }
        rebuild()
        route.uri?.takeIf { it.isNotEmpty() }?.let { importPinyinDictUri(Uri.parse(it)) }
    }

    private fun showTableConfDictDialog() {
        val confName = pendingTableConfUri?.let { activity.contentResolver.queryFileName(it) }
        val dictName = pendingTableDictUri?.let { activity.contentResolver.queryFileName(it) }
        controller.dialogState = MiuixDialogState.TableConfDictDialog(
            title = activity.getString(R.string.table_select_files),
            confTitle = activity.getString(R.string.table_conf_select_title),
            confName = confName,
            dictTitle = activity.getString(R.string.table_dict_select_title),
            dictName = dictName,
            canConfirm = pendingTableConfUri != null && pendingTableDictUri != null,
            cancelText = activity.getString(android.R.string.cancel),
            okText = activity.getString(android.R.string.ok),
            onPickConf = { tableConfLauncher.launch("*/*") },
            onPickDict = { tableDictLauncher.launch("*/*") },
            onDismiss = { controller.dialogState = null },
            onConfirm = {
                val cUri = pendingTableConfUri ?: return@TableConfDictDialog
                val dUri = pendingTableDictUri ?: return@TableConfDictDialog
                controller.dialogState = null
                scope.launch {
                    showProgress(activity.getString(R.string.loading))
                    try {
                        val cName = activity.contentResolver.queryFileName(cUri) ?: "table.conf"
                        val dName = activity.contentResolver.queryFileName(dUri) ?: "table.dict"
                        withContext(Dispatchers.IO) {
                            val cStream = activity.contentResolver.openInputStream(cUri)!!
                            val dStream = activity.contentResolver.openInputStream(dUri)!!
                            TableManager.importFromConfAndDict(cName, cStream, dName, dStream).getOrThrow()
                        }
                        controller.dialogState = null
                        onTableChanged?.invoke()
                    } catch (e: Exception) {
                        controller.dialogState = null
                        showError(e.localizedMessage ?: e.stackTraceToString())
                    }
                }
            },
        )
    }

    private fun renderTableInputMethods() {
        val title = activity.getString(R.string.table_im)
        var dirty = false
        var editMode = false
        val selected = mutableSetOf<String>()

        fun rebuild() {
            val entries = TableManager.inputMethods()
            val topActions = if (entries.isNotEmpty()) {
                listOf(
                    if (editMode) {
                        MiuixActionButton(MiuixIconKind.Delete, activity.getString(R.string.delete), selected.isNotEmpty()) {
                            entries.filter { it.name in selected }.forEach { it.delete() }
                            selected.clear()
                            editMode = false
                            dirty = true
                            rebuild()
                        }
                    } else {
                        MiuixActionButton(MiuixIconKind.Edit, activity.getString(R.string.edit)) {
                            editMode = true
                            rebuild()
                        }
                    }
                )
            } else emptyList()

            val uiItems = if (entries.isEmpty()) {
                listOf(MiuixItem.Arrow("none", activity.getString(R.string.none), showArrow = false) {})
            } else {
                entries.map { entry ->
                    if (editMode) {
                        MiuixItem.Checkbox(
                            id = entry.name,
                            title = entry.name,
                            checked = entry.name in selected,
                            onCheckedChange = { c ->
                                if (c) selected.add(entry.name) else selected.remove(entry.name)
                                rebuild()
                            },
                        )
                    } else {
                        MiuixItem.Arrow(
                            id = entry.name,
                            title = entry.name,
                            summary = if (entry.tableFileExists) null else activity.getString(R.string.table_file_does_not_exist_title),
                            onClick = {
                                replacingTable = entry
                                tableReplaceLauncher.launch("*/*")
                            },
                        )
                    }
                }
            }

            controller.pageState = MiuixPageState.StandardList(
                title = title,
                sections = listOf(MiuixSection(items = uiItems)),
                topActions = topActions,
                fabAction = if (!editMode) {
                    {
                        controller.dialogState = MiuixDialogState.ActionSheet(
                            title = activity.getString(R.string.manage_table_im),
                            actions = listOf(
                                MiuixMenuItem(activity.getString(R.string.table_from_zip)) {
                                    controller.dialogState = null
                                    tableZipLauncher.launch("application/zip")
                                },
                                MiuixMenuItem(activity.getString(R.string.table_select_files)) {
                                    pendingTableConfUri = null
                                    pendingTableDictUri = null
                                    showTableConfDictDialog()
                                },
                            ),
                            cancelText = activity.getString(android.R.string.cancel),
                            onDismiss = { controller.dialogState = null },
                        )
                    }
                } else null,
            )
        }

        onTableChanged = {
            dirty = true
            if (currentRoute is SettingsRoute.TableInputMethods) rebuild()
        }
        pageDisposeAction = {
            onTableChanged = null
            if (dirty) FcitxDaemon.restartFcitx()
        }
        customBackHandler = {
            if (editMode) {
                editMode = false
                selected.clear()
                rebuild()
                true
            } else false
        }
        rebuild()
    }
}
