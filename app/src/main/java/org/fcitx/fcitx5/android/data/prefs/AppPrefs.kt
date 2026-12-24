/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesOrientation
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode
import org.fcitx.fcitx5.android.input.keyboard.FloatingKeyboardShowMode
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase
import org.fcitx.fcitx5.android.input.keyboard.LangSwitchBehavior
import org.fcitx.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fcitx.fcitx5.android.input.keyboard.SwipeSymbolDirection
import org.fcitx.fcitx5.android.input.phrase.PhraseEntryLocation
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.popup.EmojiModifier
import org.fcitx.fcitx5.android.input.voice.engines.qwen.QwenAsrConfig
import org.fcitx.fcitx5.android.input.voice.engines.qwen.QwenAsrRegion
import org.fcitx.fcitx5.android.utils.DeviceUtil
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.vibrator

class AppPrefs(internal val sharedPreferences: SharedPreferences) {

    inner class Internal : ManagedPreferenceInternal(sharedPreferences) {
        val firstRun = bool("first_run", true)
        val lastSymbolLayout = string("last_symbol_layout", PickerWindow.Key.Symbol.name)
        val lastPickerType = string("last_picker_type", PickerWindow.Key.Emoji.name)

        // Floating keyboard prefs stored separately for portrait/landscape.
        val floatingKeyboardXPortrait = int("floating_keyboard_x_portrait", 0)
        val floatingKeyboardYPortrait = int("floating_keyboard_y_portrait", 0)
        val floatingKeyboardScalePortrait = float("floating_keyboard_scale_portrait", 1.0f)
        val floatingKeyboardScaleXPortrait = float("floating_keyboard_scale_x_portrait", 1.0f)
        val floatingKeyboardScaleYPortrait = float("floating_keyboard_scale_y_portrait", 1.0f)

        val floatingKeyboardXLandscape = int("floating_keyboard_x_landscape", 0)
        val floatingKeyboardYLandscape = int("floating_keyboard_y_landscape", 0)
        val floatingKeyboardScaleLandscape = float("floating_keyboard_scale_landscape", 1.0f)
        val floatingKeyboardScaleXLandscape = float("floating_keyboard_scale_x_landscape", 1.0f)
        val floatingKeyboardScaleYLandscape = float("floating_keyboard_scale_y_landscape", 1.0f)

        val verboseLog = bool("verbose_log", false)
        val pid = int("pid", 0)
        val editorInfoInspector = bool("editor_info_inspector", false)
        val needNotifications = bool("need_notifications", true)
    }

    inner class Advanced : ManagedPreferenceCategory(R.string.advanced, sharedPreferences) {
        val ignoreSystemCursor = switch(R.string.ignore_sys_cursor, "ignore_system_cursor", false)
        val hideKeyConfig = switch(R.string.hide_key_config, "hide_key_config", true)
        val disableAnimation = switch(R.string.disable_animation, "disable_animation", false)
        val vivoKeypressWorkaround = switch(
            R.string.vivo_keypress_workaround,
            "vivo_keypress_workaround",
            // there's some feedback that this workaround is no longer necessary on Origin OS 4, which based on Android 14
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE && DeviceUtil.isVivoOriginOS
        )
        val ignoreSystemWindowInsets = switch(
            R.string.ignore_system_window_insets, "ignore_system_window_insets", false
        )
        val keyboardHeightPercentBase = enumList(
            R.string.keyboard_height_percent_base,
            "keyboard_height_percent_base",
            KeyboardHeightPercentBase.DisplayMetrics
        )
    }

    inner class Keyboard : ManagedPreferenceCategory(R.string.virtual_keyboard, sharedPreferences) {
        val hapticOnKeyPress =
            enumList(
                R.string.button_haptic_feedback,
                "haptic_on_keypress",
                InputFeedbackMode.FollowingSystem
            )

        val hapticOnKeyUp = switch(
            R.string.button_up_haptic_feedback,
            "haptic_on_keyup",
            false
        ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }

        val hapticOnRepeat = switch(
            R.string.haptic_on_repeat,
            "haptic_on_repeat",
            false
        ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }

        val buttonPressVibrationMilliseconds: ManagedPreference.PInt
        val buttonLongPressVibrationMilliseconds: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.button_vibration_milliseconds,
                R.string.button_press,
                "button_vibration_press_milliseconds",
                0,
                R.string.button_long_press,
                "button_vibration_long_press_milliseconds",
                0,
                0,
                100,
                "ms",
                defaultLabel = R.string.system_default
            ) { hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled }
            buttonPressVibrationMilliseconds = primary
            buttonLongPressVibrationMilliseconds = secondary
        }

        val buttonPressVibrationAmplitude: ManagedPreference.PInt
        val buttonLongPressVibrationAmplitude: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.button_vibration_amplitude,
                R.string.button_press,
                "button_vibration_press_amplitude",
                0,
                R.string.button_long_press,
                "button_vibration_long_press_amplitude",
                0,
                0,
                255,
                defaultLabel = R.string.system_default
            ) {
                (hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled)
                        // hide this if using default duration
                        && (buttonPressVibrationMilliseconds.getValue() != 0 || buttonLongPressVibrationMilliseconds.getValue() != 0)
                        && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appContext.vibrator.hasAmplitudeControl())
            }
            buttonPressVibrationAmplitude = primary
            buttonLongPressVibrationAmplitude = secondary
        }

        val soundOnKeyPress = enumList(
            R.string.button_sound,
            "sound_on_keypress",
            InputFeedbackMode.FollowingSystem
        )
        val soundOnKeyPressVolume = int(
            R.string.button_sound_volume,
            "button_sound_volume",
            0,
            0,
            100,
            "%",
            defaultLabel = R.string.system_default
        ) {
            soundOnKeyPress.getValue() != InputFeedbackMode.Disabled
        }
        val focusChangeResetKeyboard =
            switch(R.string.reset_keyboard_on_focus_change, "reset_keyboard_on_focus_change", true)
        val expandToolbarByDefault =
            switch(R.string.expand_toolbar_by_default, "expand_toolbar_by_default", false)
        val inlineSuggestions = switch(R.string.inline_suggestions, "inline_suggestions", true)
        val toolbarNumRowOnPassword =
            switch(R.string.toolbar_num_row_on_password, "toolbar_num_row_on_password", true)
        val popupOnKeyPress = switch(R.string.popup_on_key_press, "popup_on_key_press", true)
        val keepLettersUppercase = switch(
            R.string.keep_keyboard_letters_uppercase,
            "keep_keyboard_letters_uppercase",
            false
        )
        val showShuangpinHints = switch(
            R.string.show_shuangpin_hints,
            "show_shuangpin_hints",
            false,
            summary = R.string.show_shuangpin_hints_summary
        )
        val floatingKeyboard = switch(
            R.string.floating_keyboard,
            "floating_keyboard",
            false
        )

        val floatingKeyboardShowMode = enumList(
            R.string.floating_keyboard_show_mode,
            "floating_keyboard_show_mode",
            FloatingKeyboardShowMode.Always
        ) { floatingKeyboard.getValue() }

        val floatingKeyboardHideOnFocusLoss = switch(
            R.string.floating_keyboard_hide_on_focus_loss,
            "floating_keyboard_hide_on_focus_loss",
            false
        ) { floatingKeyboard.getValue() }

        val showVoiceInputButton =
            switch(R.string.show_voice_input_button, "show_voice_input_button", false)
        val preferredVoiceInput = voiceInputPreference(
            R.string.preferred_voice_input, "preferred_voice_input", ""
        ) { showVoiceInputButton.getValue() }

        val expandKeypressArea =
            switch(R.string.expand_keypress_area, "expand_keypress_area", false)
        val swipeSymbolDirection = enumList(
            R.string.swipe_symbol_behavior,
            "swipe_symbol_behavior",
            SwipeSymbolDirection.Down
        )
        val longPressDelay = int(
            R.string.keyboard_long_press_delay,
            "keyboard_long_press_delay",
            300,
            100,
            700,
            "ms",
            10
        )
        val spaceKeyLongPressBehavior = enumList(
            R.string.space_long_press_behavior,
            "space_long_press_behavior",
            SpaceLongPressBehavior.None
        )
        val spaceSwipeMoveCursor =
            switch(R.string.space_swipe_move_cursor, "space_swipe_move_cursor", true)
        val showLangSwitchKey =
            switch(R.string.show_lang_switch_key, "show_lang_switch_key", true)
        val langSwitchKeyBehavior = enumList(
            R.string.lang_switch_key_behavior,
            "lang_switch_key_behavior",
            LangSwitchBehavior.Enumerate
        ) { showLangSwitchKey.getValue() }

        val keyboardHeightPercent: ManagedPreference.PInt
        val keyboardHeightPercentLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_height,
                R.string.portrait,
                "keyboard_height_percent",
                30,
                R.string.landscape,
                "keyboard_height_percent_landscape",
                49,
                10,
                90,
                "%"
            )
            keyboardHeightPercent = primary
            keyboardHeightPercentLandscape = secondary
        }

        val keyboardSidePadding: ManagedPreference.PInt
        val keyboardSidePaddingLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_side_padding,
                R.string.portrait,
                "keyboard_side_padding",
                0,
                R.string.landscape,
                "keyboard_side_padding_landscape",
                0,
                0,
                300,
                "dp"
            )
            keyboardSidePadding = primary
            keyboardSidePaddingLandscape = secondary
        }

        val keyboardBottomPadding: ManagedPreference.PInt
        val keyboardBottomPaddingLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.keyboard_bottom_padding,
                R.string.portrait,
                "keyboard_bottom_padding",
                0,
                R.string.landscape,
                "keyboard_bottom_padding_landscape",
                0,
                0,
                100,
                "dp"
            )
            keyboardBottomPadding = primary
            keyboardBottomPaddingLandscape = secondary
        }

        val horizontalCandidateStyle = enumList(
            R.string.horizontal_candidate_style,
            "horizontal_candidate_style",
            HorizontalCandidateMode.AutoFillWidth
        )
        val horizontalCandidateSwipePaging = switch(
            R.string.horizontal_candidate_swipe_paging,
            "horizontal_candidate_swipe_paging",
            true,
            summary = R.string.horizontal_candidate_swipe_paging_summary
        )
        val expandedCandidateStyle = enumList(
            R.string.expanded_candidate_style,
            "expanded_candidate_style",
            ExpandedCandidateStyle.Grid
        )

        val expandedCandidateGridSpanCount: ManagedPreference.PInt
        val expandedCandidateGridSpanCountLandscape: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.expanded_candidate_grid_span_count,
                R.string.portrait,
                "expanded_candidate_grid_span_count_portrait",
                6,
                R.string.landscape,
                "expanded_candidate_grid_span_count_landscape",
                8,
                4,
                12,
            )
            expandedCandidateGridSpanCount = primary
            expandedCandidateGridSpanCountLandscape = secondary
        }

    }

    inner class Candidates :
        ManagedPreferenceCategory(R.string.candidates_window, sharedPreferences) {
        val mode = enumList(
            R.string.show_candidates_window,
            "show_candidates_window",
            FloatingCandidatesMode.InputDevice
        )

        val orientation = enumList(
            R.string.candidates_orientation,
            "candidates_window_orientation",
            FloatingCandidatesOrientation.Automatic
        )

        val windowMinWidth = int(
            R.string.candidates_window_min_width,
            "candidates_window_min_width",
            0,
            0,
            640,
            "dp",
            10
        )

        val windowPadding =
            int(R.string.candidates_window_padding, "candidates_window_padding", 4, 0, 32, "dp")

        val fontSize =
            int(R.string.candidates_font_size, "candidates_window_font_size", 20, 4, 64, "sp")

        val windowRadius =
            int(R.string.candidates_window_radius, "candidates_window_radius", 0, 0, 48, "dp")

        val itemPaddingVertical: ManagedPreference.PInt
        val itemPaddingHorizontal: ManagedPreference.PInt

        init {
            val (primary, secondary) = twinInt(
                R.string.candidates_padding,
                R.string.vertical,
                "candidates_item_padding_vertical",
                2,
                R.string.horizontal,
                "candidates_item_padding_horizontal",
                4,
                0,
                64,
                "dp"
            )
            itemPaddingVertical = primary
            itemPaddingHorizontal = secondary
        }
    }

    inner class Clipboard : ManagedPreferenceCategory(R.string.clipboard, sharedPreferences) {
        val clipboardListening = switch(R.string.clipboard_listening, "clipboard_enable", true)
        val clipboardHistoryLimit = int(
            R.string.clipboard_limit,
            "clipboard_limit",
            10,
        ) { clipboardListening.getValue() }
        val clipboardSuggestion = switch(
            R.string.clipboard_suggestion, "clipboard_suggestion", true
        ) { clipboardListening.getValue() }
        val clipboardItemTimeout = int(
            R.string.clipboard_suggestion_timeout,
            "clipboard_item_timeout",
            30,
            -1,
            Int.MAX_VALUE,
            "s"
        ) { clipboardListening.getValue() && clipboardSuggestion.getValue() }
        val clipboardReturnAfterPaste = switch(
            R.string.clipboard_return_after_paste, "clipboard_return_after_paste", false
        ) { clipboardListening.getValue() }
        val clipboardMaskSensitive = switch(
            R.string.clipboard_mask_sensitive, "clipboard_mask_sensitive", true
        ) { clipboardListening.getValue() }
        val clipboardSingleColumn = switch(
            R.string.clipboard_single_column, "clipboard_single_column", false
        ) { clipboardListening.getValue() }
        val clipboardEntityRecognition = switch(
            R.string.clipboard_entity_recognition,
            "clipboard_entity_recognition",
            true,
            summary = R.string.clipboard_entity_recognition_summary
        ) { clipboardListening.getValue() }
        val syncClipboardEnabled = switch(
            R.string.sync_clipboard_enable, "sync_clipboard_enable", false
        ) { clipboardListening.getValue() }
        val syncClipboardServerUrl = string(
            R.string.sync_clipboard_server_url, "sync_clipboard_server_url", ""
        ) { clipboardListening.getValue() && syncClipboardEnabled.getValue() }
        val syncClipboardUsername = string(
            R.string.sync_clipboard_username, "sync_clipboard_username", ""
        ) { clipboardListening.getValue() && syncClipboardEnabled.getValue() }
        val syncClipboardPassword = string(
            R.string.sync_clipboard_password, "sync_clipboard_password", ""
        ) { clipboardListening.getValue() && syncClipboardEnabled.getValue() }
        val syncClipboardAutoUpload = switch(
            R.string.sync_clipboard_auto_upload, "sync_clipboard_auto_upload", true
        ) { clipboardListening.getValue() && syncClipboardEnabled.getValue() }
        val syncClipboardAutoPull = switch(
            R.string.sync_clipboard_auto_pull, "sync_clipboard_auto_pull", true
        ) { clipboardListening.getValue() && syncClipboardEnabled.getValue() }
        val syncClipboardWriteSystem = switch(
            R.string.sync_clipboard_write_system, "sync_clipboard_write_system", true
        ) { clipboardListening.getValue() && syncClipboardEnabled.getValue() }
    }

    inner class CommonPhrase : ManagedPreferenceCategory(R.string.common_phrase, sharedPreferences) {
        val phraseEntryLocation = enumList(
            R.string.phrase_entry_location,
            "phrase_entry_location",
            PhraseEntryLocation.Toolbar
        )
        val phraseReturnAfterInsert = switch(
            R.string.phrase_return_after_insert, "phrase_return_after_insert", false
        )
        val phraseSingleColumn = switch(
            R.string.phrase_single_column, "phrase_single_column", false
        )
    }

    inner class Voice : ManagedPreferenceCategory(R.string.voice_input, sharedPreferences) {
        val isVoiceInputEnabled = switch(
            R.string.enable_voice_input,
            "enable_voice_input",
            false
        )

        val voiceEngine = string(
            R.string.voice_engine,
            "voice_engine",
            "iflytek"
        ) { isVoiceInputEnabled.getValue() }

        // ── iFlytek (RTASR LLM API) ──────────────────────────────────────

        val iflytekAppId = string(
            R.string.iflytek_app_id,
            "iflytek_app_id",
            ""
        ) { isVoiceInputEnabled.getValue() }
        val iflytekAccessKeyId = string(
            R.string.iflytek_access_key_id,
            "iflytek_access_key_id",
            ""
        ) { isVoiceInputEnabled.getValue() }
        val iflytekAccessKeySecret = string(
            R.string.iflytek_access_key_secret,
            "iflytek_access_key_secret",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val iflytekLang = string(
            R.string.iflytek_lang,
            "iflytek_lang",
            "autodialect"
        ) { isVoiceInputEnabled.getValue() }

        // ── Doubao (ByteDance Volcano Engine SAUC ASR) ──────────────────────

        val doubaoApiKey = string(
            R.string.doubao_api_key,
            "doubao_api_key",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val doubaoResourceId = string(
            R.string.doubao_resource_id,
            "doubao_resource_id",
            "volc.bigasr.sauc.duration"
        ) { isVoiceInputEnabled.getValue() }

        // ── iFlytek Standard RTASR ──────────────────────────────────────────────

        val iflytekStdAppId = string(
            R.string.iflytek_std_app_id,
            "iflytek_std_app_id",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val iflytekStdApiKey = string(
            R.string.iflytek_std_api_key,
            "iflytek_std_api_key",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val iflytekStdLang = string(
            R.string.iflytek_std_lang,
            "iflytek_std_lang",
            "cn"
        ) { isVoiceInputEnabled.getValue() }

        // ── Aliyun Model Studio Qwen-Audio-ASR-Message ─────────────────────────

        val qwenAsrApiKey = string(
            R.string.qwen_asr_api_key,
            "qwen_asr_api_key",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrWorkspaceId = string(
            R.string.qwen_asr_workspace_id,
            "qwen_asr_workspace_id",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrRegion = list(
            R.string.qwen_asr_region,
            "qwen_asr_region",
            QwenAsrRegion.CN_BEIJING,
            object : ManagedPreference.StringLikeCodec<QwenAsrRegion> {
                override fun encode(x: QwenAsrRegion): String = x.code
                override fun decode(raw: String): QwenAsrRegion = QwenAsrRegion.fromCode(raw)
            },
            QwenAsrRegion.entries,
            QwenAsrRegion.entries.map { it.stringRes },
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrModel = string(
            R.string.qwen_asr_model,
            "qwen_asr_model",
            QwenAsrConfig.DEFAULT_MODEL
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrEndpoint = string(
            R.string.qwen_asr_endpoint,
            "qwen_asr_endpoint",
            ""
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrIntermediateResult = switch(
            R.string.qwen_asr_intermediate_result,
            "qwen_asr_intermediate_result",
            true
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrDisfluencyRemoval = switch(
            R.string.qwen_asr_disfluency_removal,
            "qwen_asr_disfluency_removal",
            false
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrKeepDialect = switch(
            R.string.qwen_asr_keep_dialect,
            "qwen_asr_keep_dialect",
            false
        ) { isVoiceInputEnabled.getValue() }

        val qwenAsrLanguageHints = string(
            R.string.qwen_asr_language_hints,
            "qwen_asr_language_hints",
            ""
        ) { isVoiceInputEnabled.getValue() }

        // ── DeepSeek ASR ───────────────────────────────────────────────────────

        val deepSeekAsrApiKey = string(
            R.string.deepseek_asr_api_key,
            "deepseek_asr_api_key",
            ""
        ) { isVoiceInputEnabled.getValue() }

    }

    inner class Symbols : ManagedPreferenceCategory(R.string.emoji_and_symbols, sharedPreferences) {
        val hideUnsupportedEmojis = switch(
            R.string.hide_unsupported_emojis,
            "hide_unsupported_emojis",
            true
        )

        val defaultEmojiSkinTone = enumList(
            R.string.default_emoji_skin_tone,
            "default_emoji_skin_tone",
            EmojiModifier.SkinTone.Default,
        )
    }

    private val providers = mutableListOf<ManagedPreferenceProvider>()
    private val syncableExternalCategories = mutableListOf<ManagedPreferenceCategory>()

    fun <T : ManagedPreferenceProvider> registerProvider(
        providerF: (SharedPreferences) -> T
    ): T {
        val provider = providerF(sharedPreferences)
        providers.add(provider)
        return provider
    }

    internal fun registerExternalCategory(category: ManagedPreferenceCategory) {
        if (category !in providers) {
            providers.add(category)
        }
        if (category !in syncableExternalCategories) {
            syncableExternalCategories.add(category)
        }
    }

    private fun <T : ManagedPreferenceProvider> T.register() = this.apply {
        registerProvider { this }
    }

    val internal = Internal().register()
    val keyboard = Keyboard().register()
    val candidates = Candidates().register()
    val clipboard = Clipboard().register()
    val commonPhrase = CommonPhrase().register()
    val symbols = Symbols().register()
    val advanced = Advanced().register()
    val voice = Voice().register()

    @Keep
    private val onSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null) {
                providers.forEach { it.invalidateAllCaches() }
                return@OnSharedPreferenceChangeListener
            }
            providers.forEach {
                it.fireChange(key)
            }
        }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = appContext.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            listOf(
                internal.verboseLog,
                internal.editorInfoInspector,
                advanced.ignoreSystemCursor,
                advanced.disableAnimation,
                advanced.vivoKeypressWorkaround
            ).forEach {
                it.putValueTo(this@edit)
            }
            listOf(
                keyboard,
                candidates,
                clipboard,
                commonPhrase,
                voice
            ).plus(syncableExternalCategories).forEach { category ->
                category.managedPreferences.forEach {
                    it.value.putValueTo(this@edit)
                }
            }
        }
    }

    companion object {
        private var instance: AppPrefs? = null

        /**
         * MUST call before use
         */
        fun init(sharedPreferences: SharedPreferences) {
            if (instance != null)
                return
            instance = AppPrefs(sharedPreferences)
            sharedPreferences.registerOnSharedPreferenceChangeListener(getInstance().onSharedPreferenceChangeListener)
        }

        fun getInstance() = instance!!
    }
}
