package com.votube.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.votube.app.BuildConfig
import com.votube.app.R
import com.votube.app.bridge.VotStorage
import com.votube.app.databinding.BottomSheetSettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

interface VotSettingsHost {
    fun getVotStorage(): VotStorage
    fun getVotVersion(): String
    fun isVotCustomOverride(): Boolean
    fun isVotEngineActive(): Boolean
    fun getXhrRequestCount(): Int
    fun onVotSettingUpdated(key: String, oldRaw: String?, newRaw: String)
    fun onBackgroundAudioToggled(enabled: Boolean)
    fun onPipToggled()
    fun onNavigateHome()
    fun onNavigateBack()
    fun onReloadPage()
    fun onShareCurrentPage()
    fun onCheckAppUpdateManual()
    fun onUpdateVotEngine(onResult: (Result<String>) -> Unit)
    fun onResetVotEngine(): String
}

class VotSettingsBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetSettingsBinding? = null
    private val binding get() = _binding!!

    private data class LanguageOption(val code: String, val label: String)
    private data class PositionOption(val value: String, val label: String)
    private data class ProxyOption(val mode: Int, val label: String)

    private val languages = listOf(
        LanguageOption("ru", "Русский (ru)"),
        LanguageOption("uk", "Українська (uk)"),
        LanguageOption("en", "English (en)"),
        LanguageOption("kk", "Қазақша (kk)"),
        LanguageOption("de", "Deutsch (de)"),
        LanguageOption("es", "Español (es)"),
        LanguageOption("fr", "Français (fr)"),
        LanguageOption("it", "Italiano (it)"),
        LanguageOption("pl", "Polski (pl)"),
        LanguageOption("tr", "Türkçe (tr)"),
        LanguageOption("zh", "中文 (zh)"),
        LanguageOption("ja", "日本語 (ja)")
    )

    private val positions = listOf(
        PositionOption("default", "По умолчанию"),
        PositionOption("top", "Сверху"),
        PositionOption("left", "Слева"),
        PositionOption("right", "Справа")
    )

    private val proxyModes = listOf(
        ProxyOption(0, "Выкл (напрямую)"),
        ProxyOption(1, "Прокси перевода (рекомендуется при сбоях)"),
        ProxyOption(2, "Полный прокси (перевод + аудио)")
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val host = activity as? VotSettingsHost ?: run {
            dismissAllowingStateLoss()
            return
        }
        val storage = host.getVotStorage()

        updateStatusHeader(host)
        setupQuickActions(host)
        setupLanguageSelector(host, storage)
        setupProxySelector(host, storage)
        setupPositionSelector(host, storage)
        setupSwitchesAndSliders(host, storage)
        setupSponsorBlockAndAdSkip(host, storage)
        setupUpdateControls(host)
    }

    private fun updateStatusHeader(host: VotSettingsHost) {
        val active = host.isVotEngineActive()
        val version = host.getVotVersion()
        val source = if (host.isVotCustomOverride()) "обновлён" else "встроенный"
        val xhrCount = host.getXhrRequestCount()

        binding.tvAppHeader.text = "VOTube v${BuildConfig.VERSION_NAME}"
        binding.statusDot.setBackgroundResource(
            if (active) R.drawable.bg_status_dot_active else R.drawable.bg_status_dot_idle
        )
        binding.tvStatusSubtitle.text = if (active) {
            "VOT v$version ($source) · запросов: $xhrCount"
        } else {
            "VOT v$version · откройте видео YouTube"
        }
    }

    private fun setupQuickActions(host: VotSettingsHost) {
        binding.btnActionHome.setOnClickListener {
            host.onNavigateHome()
            dismissAllowingStateLoss()
        }
        binding.btnActionBack.setOnClickListener {
            host.onNavigateBack()
            dismissAllowingStateLoss()
        }
        binding.btnActionReload.setOnClickListener {
            host.onReloadPage()
            dismissAllowingStateLoss()
        }
        binding.btnActionShare.setOnClickListener {
            host.onShareCurrentPage()
            dismissAllowingStateLoss()
        }
    }

    private fun setupLanguageSelector(host: VotSettingsHost, storage: VotStorage) {
        val labels = languages.map { it.label }
        val adapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_dark, labels)
        binding.dropdownLanguage.setAdapter(adapter)

        val currentCode = storage.getStringValue(VotStorage.KEY_RESPONSE_LANGUAGE, "ru")
        val initial = languages.firstOrNull { it.code == currentCode } ?: languages.first()
        binding.dropdownLanguage.setText(initial.label, false)

        binding.dropdownLanguage.setOnItemClickListener { _, _, position, _ ->
            val selected = languages[position]
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_RESPONSE_LANGUAGE, selected.code)
            host.onVotSettingUpdated(VotStorage.KEY_RESPONSE_LANGUAGE, oldRaw, newRaw)
        }
    }

    private fun setupProxySelector(host: VotSettingsHost, storage: VotStorage) {
        val labels = proxyModes.map { it.label }
        val adapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_dark, labels)
        binding.dropdownProxyMode.setAdapter(adapter)

        val currentMode = storage.getIntValue(VotStorage.KEY_TRANSLATE_PROXY_ENABLED, 0)
        val initial = proxyModes.firstOrNull { it.mode == currentMode } ?: proxyModes.first()
        binding.dropdownProxyMode.setText(initial.label, false)

        binding.dropdownProxyMode.setOnItemClickListener { _, _, position, _ ->
            val selected = proxyModes[position]
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_TRANSLATE_PROXY_ENABLED, selected.mode)
            host.onVotSettingUpdated(VotStorage.KEY_TRANSLATE_PROXY_ENABLED, oldRaw, newRaw)
        }
    }

    private fun setupPositionSelector(host: VotSettingsHost, storage: VotStorage) {
        val labels = positions.map { it.label }
        val adapter = ArrayAdapter(requireContext(), R.layout.item_dropdown_dark, labels)
        binding.dropdownButtonPos.setAdapter(adapter)

        val currentPos = storage.getStringValue(VotStorage.KEY_BUTTON_POS, "default")
        val initial = positions.firstOrNull { it.value == currentPos } ?: positions.first()
        binding.dropdownButtonPos.setText(initial.label, false)

        binding.dropdownButtonPos.setOnItemClickListener { _, _, position, _ ->
            val selected = positions[position]
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_BUTTON_POS, selected.value)
            host.onVotSettingUpdated(VotStorage.KEY_BUTTON_POS, oldRaw, newRaw)
        }
    }

    private fun setupSwitchesAndSliders(host: VotSettingsHost, storage: VotStorage) {
        val transVol = storage.getIntValue(VotStorage.KEY_DEFAULT_VOLUME, 100).coerceIn(0, 100)
        binding.sliderTranslationVolume.value = snapToStep(transVol)
        binding.tvTranslationVolumeValue.text = "$transVol%"
        binding.sliderTranslationVolume.addOnChangeListener { _, value, fromUser ->
            val intVal = value.toInt()
            binding.tvTranslationVolumeValue.text = "$intVal%"
            if (fromUser) {
                val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_DEFAULT_VOLUME, intVal)
                host.onVotSettingUpdated(VotStorage.KEY_DEFAULT_VOLUME, oldRaw, newRaw)
            }
        }

        val origVol = storage.getIntValue(VotStorage.KEY_AUTO_VOLUME, 15).coerceIn(0, 100)
        binding.sliderOriginalVolume.value = snapToStep(origVol)
        binding.tvOriginalVolumeValue.text = "$origVol%"
        binding.sliderOriginalVolume.addOnChangeListener { _, value, fromUser ->
            val intVal = value.toInt()
            binding.tvOriginalVolumeValue.text = "$intVal%"
            if (fromUser) {
                val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_AUTO_VOLUME, intVal)
                host.onVotSettingUpdated(VotStorage.KEY_AUTO_VOLUME, oldRaw, newRaw)
            }
        }

        binding.switchAutoTranslate.isChecked =
            storage.getBooleanValue(VotStorage.KEY_AUTO_TRANSLATE, false)
        binding.switchAutoTranslate.setOnCheckedChangeListener { _, isChecked ->
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_AUTO_TRANSLATE, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_AUTO_TRANSLATE, oldRaw, newRaw)
        }

        binding.switchSmartDucking.isChecked =
            storage.getBooleanValue(VotStorage.KEY_ENABLED_SMART_DUCKING, true)
        binding.switchSmartDucking.setOnCheckedChangeListener { _, isChecked ->
            val (oldDuck, newDuck) = storage.setTypedValue(VotStorage.KEY_ENABLED_SMART_DUCKING, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_ENABLED_SMART_DUCKING, oldDuck, newDuck)
            val (oldAutoVol, newAutoVol) = storage.setTypedValue(VotStorage.KEY_ENABLED_AUTO_VOLUME, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_ENABLED_AUTO_VOLUME, oldAutoVol, newAutoVol)
        }

        binding.switchLivelyVoice.isChecked =
            storage.getBooleanValue(VotStorage.KEY_USE_LIVELY_VOICE, false)
        binding.switchLivelyVoice.setOnCheckedChangeListener { _, isChecked ->
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_USE_LIVELY_VOICE, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_USE_LIVELY_VOICE, oldRaw, newRaw)
        }

        binding.switchAudioDownload.isChecked =
            storage.getBooleanValue(VotStorage.KEY_USE_AUDIO_DOWNLOAD, true)
        binding.switchAudioDownload.setOnCheckedChangeListener { _, isChecked ->
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_USE_AUDIO_DOWNLOAD, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_USE_AUDIO_DOWNLOAD, oldRaw, newRaw)
        }

        binding.switchBackgroundAudio.isChecked = storage.backgroundAudioEnabled
        binding.switchBackgroundAudio.setOnCheckedChangeListener { _, isChecked ->
            storage.backgroundAudioEnabled = isChecked
            host.onBackgroundAudioToggled(isChecked)
        }

        binding.switchPip.isChecked = storage.pipEnabled
        binding.switchPip.setOnCheckedChangeListener { _, isChecked ->
            storage.pipEnabled = isChecked
            host.onPipToggled()
        }
    }

    private fun setupSponsorBlockAndAdSkip(host: VotSettingsHost, storage: VotStorage) {
        val sbEnabled = storage.getBooleanValue(VotStorage.KEY_SB_ENABLED, false)
        binding.switchSponsorBlock.isChecked = sbEnabled
        binding.switchAutoSkip.visibility = if (sbEnabled) View.VISIBLE else View.GONE
        binding.switchAutoSkip.isChecked = storage.getBooleanValue(VotStorage.KEY_SB_AUTO_SKIP, false)
        binding.switchAutoSkip.setOnCheckedChangeListener { _, checked ->
            val key = VotStorage.KEY_SB_AUTO_SKIP
            val (oldRaw, newRaw) = storage.setTypedValue(key, checked)
            host.onVotSettingUpdated(key, oldRaw, newRaw)
        }
        binding.chipGroupSponsorCategories.visibility = if (sbEnabled) View.VISIBLE else View.GONE

        binding.switchSponsorBlock.setOnCheckedChangeListener { _, isChecked ->
            binding.switchAutoSkip.visibility = if (isChecked) View.VISIBLE else View.GONE
            binding.chipGroupSponsorCategories.visibility = if (isChecked) View.VISIBLE else View.GONE
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_SB_ENABLED, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_SB_ENABLED, oldRaw, newRaw)
        }

        val categoryBindings = listOf(
            binding.chipSbSponsor to VotStorage.KEY_SB_CAT_SPONSOR,
            binding.chipSbSelfPromo to VotStorage.KEY_SB_CAT_SELFPROMO,
            binding.chipSbInteraction to VotStorage.KEY_SB_CAT_INTERACTION,
            binding.chipSbIntro to VotStorage.KEY_SB_CAT_INTRO,
            binding.chipSbOutro to VotStorage.KEY_SB_CAT_OUTRO
        )
        categoryBindings.forEach { (chip, key) ->
            chip.isChecked = storage.getBooleanValue(key, true)
            chip.setOnCheckedChangeListener { _, isChecked ->
                val (oldRaw, newRaw) = storage.setTypedValue(key, isChecked)
                host.onVotSettingUpdated(key, oldRaw, newRaw)
            }
        }

        binding.switchHighlightSkip.isChecked = storage.getBooleanValue(VotStorage.KEY_HIGHLIGHT_SKIP, false)
        binding.switchHighlightSkip.setOnCheckedChangeListener { _, isChecked ->
            val (oldRaw, newRaw) = storage.setTypedValue(VotStorage.KEY_HIGHLIGHT_SKIP, isChecked)
            host.onVotSettingUpdated(VotStorage.KEY_HIGHLIGHT_SKIP, oldRaw, newRaw)
        }
    }

    private fun setupUpdateControls(host: VotSettingsHost) {
        binding.btnCheckAppUpdate.setOnClickListener {
            dismissAllowingStateLoss()
            host.onCheckAppUpdateManual()
        }

        binding.btnResetEngine.visibility = if (host.isVotCustomOverride()) View.VISIBLE else View.GONE

        binding.btnUpdateEngine.setOnClickListener {
            binding.btnUpdateEngine.isEnabled = false
            binding.btnUpdateEngine.text = "Загрузка движка VOT..."
            host.onUpdateVotEngine { result ->
                if (!isAdded || _binding == null) return@onUpdateVotEngine
                binding.btnUpdateEngine.isEnabled = true
                binding.btnUpdateEngine.text = getString(R.string.btn_update_vot_engine)
                result.onSuccess { newVersion ->
                    Toast.makeText(
                        requireContext(),
                        "VOT обновлён до v$newVersion. Перезагружаю страницу...",
                        Toast.LENGTH_LONG
                    ).show()
                    updateStatusHeader(host)
                    binding.btnResetEngine.visibility = View.VISIBLE
                    host.onReloadPage()
                    dismissAllowingStateLoss()
                }.onFailure { err ->
                    Toast.makeText(
                        requireContext(),
                        "Не удалось обновить VOT: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        binding.btnResetEngine.setOnClickListener {
            lifecycleScope.launch {
                val bundledVersion = withContext(Dispatchers.IO) { host.onResetVotEngine() }
                if (!isAdded || _binding == null) return@launch
                Toast.makeText(
                    requireContext(),
                    "Восстановлен встроенный VOT v$bundledVersion",
                    Toast.LENGTH_SHORT
                ).show()
                updateStatusHeader(host)
                binding.btnResetEngine.visibility = View.GONE
                host.onReloadPage()
                dismissAllowingStateLoss()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "VotSettingsBottomSheet"
        private const val VOLUME_STEP = 5

        /**
         * The page stores any percentage, while the slider throws on values between its steps.
         * The label keeps showing the exact number.
         */
        fun snapToStep(percent: Int): Float =
            (percent.coerceIn(0, 100) / VOLUME_STEP.toFloat()).roundToInt() * VOLUME_STEP.toFloat()
    }
}
