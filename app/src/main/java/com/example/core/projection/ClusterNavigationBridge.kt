package com.example.core.projection

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Snapshot of the experimental instrument cluster navigation forwarding bridge.
 *
 * Original Baidu CarLife protocol in Jetta VS7 does NOT include native instrument-cluster
 * turn-by-turn forwarding, so this bridge is strictly OFF by default and operates only when
 * explicitly enabled by the user using standard system Intent discovery without touching
 * H.264 video, audio 0x0003, or touch 0x0006 streams.
 */
data class ClusterNavigationStatus(
    val enabled: Boolean = false,
    val channelAvailable: Boolean = false,
    val channelLabel: String = "Канал приборной панели не обнаружен (CarLife не поддерживает приборку)",
    val activeNavigatorPackage: String? = null,
    val lastManeuverSummary: String? = null,
    val lastDispatchedEpochMs: Long = 0L,
    val lastStatusDetail: String = "Выкл — стандартный режим CarLife без вывода на приборку"
)

/**
 * Passive, experimental bridge for forwarding brief turn-by-turn metadata from active
 * 2ГИС / Яндекс navigation notifications onto an available system cluster Intent receiver
 * when explicitly enabled. Fails softly with zero crashes and zero impact on streaming.
 */
object ClusterNavigationBridge {
    const val ACTION_CLUSTER_NAV_UPDATE = "com.example.carlife.ACTION_CLUSTER_NAVIGATION_UPDATE"
    const val ACTION_ANDROID_CAR_CLUSTER_NAV = "android.car.intent.action.CLUSTER_NAVIGATION"

    private val SUPPORTED_NAV_PACKAGES = setOf(
        "ru.dublgis.dgismobile",
        "ru.yandex.yandexmaps",
        "ru.yandex.yandexnavi"
    )

    private val _status = MutableStateFlow(ClusterNavigationStatus())
    val status: StateFlow<ClusterNavigationStatus> = _status.asStateFlow()

    fun syncFromPreferences(context: Context): ClusterNavigationStatus {
        val enabled = CarLifeUiLayoutPreferences.config.value.clusterNavigationOutputEnabled
        return if (!enabled) {
            val disabled = ClusterNavigationStatus(
                enabled = false,
                channelAvailable = false,
                channelLabel = "Отключено в настройках (CarLife не включает вывод на приборку)",
                lastStatusDetail = "Выкл — не выполняет никаких действий для приборной панели"
            )
            _status.value = disabled
            disabled
        } else {
            probeChannelAvailability(context)
        }
    }

    fun setEnabled(context: Context, enabled: Boolean): ClusterNavigationStatus {
        CarLifeUiLayoutPreferences.setClusterNavigationOutputEnabled(context, enabled)
        return syncFromPreferences(context)
    }

    fun probeChannelAvailability(context: Context): ClusterNavigationStatus {
        val enabled = CarLifeUiLayoutPreferences.config.value.clusterNavigationOutputEnabled
        if (!enabled) {
            val disabled = ClusterNavigationStatus(
                enabled = false,
                channelAvailable = false,
                channelLabel = "Отключено в настройках",
                lastStatusDetail = "Выкл — не выполняет никаких действий для приборной панели"
            )
            _status.value = disabled
            return disabled
        }

        val appCtx = context.applicationContext ?: context
        val hasCarClusterReceiver = hasBroadcastReceiverForAction(appCtx, ACTION_ANDROID_CAR_CLUSTER_NAV)
        val hasCustomClusterReceiver = hasBroadcastReceiverForAction(appCtx, ACTION_CLUSTER_NAV_UPDATE)
        val available = hasCarClusterReceiver || hasCustomClusterReceiver
        val channelLabel = when {
            hasCarClusterReceiver -> "Системный Intent-канал приборной панели доступен"
            hasCustomClusterReceiver -> "Внешний Intent-мост приборной панели обнаружен"
            else -> "Канал приборной панели не поддерживается в CarLife / системе"
        }
        val detail = if (available) {
            "Готов: краткие подсказки активного навигатора будут передаваться через Intent без вмешательства в видеопоток"
        } else {
            "В оригинальном CarLife нет канала приборки — включён пассивный безопасный режим (ошибки игнорируются)"
        }

        val updated = _status.value.copy(
            enabled = true,
            channelAvailable = available,
            channelLabel = channelLabel,
            lastStatusDetail = detail
        )
        _status.value = updated
        return updated
    }

    fun isSupportedNavigatorPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        return pkg in SUPPORTED_NAV_PACKAGES
    }

    /**
     * Forwards brief navigation text ONLY when the experimental switch is ON and ONLY for supported
     * navigators (2ГИС / Яндекс). When OFF or unsupported, returns immediately without errors.
     */
    fun publishNavigatorSummaryIfEnabled(
        context: Context,
        sourcePackage: String?,
        title: String?,
        text: String?
    ): Boolean {
        if (!CarLifeUiLayoutPreferences.config.value.clusterNavigationOutputEnabled) {
            return false
        }
        val pkg = sourcePackage?.trim().orEmpty()
        if (!isSupportedNavigatorPackage(pkg)) {
            return false
        }
        val cleanTitle = title?.trim().orEmpty().take(48)
        val cleanText = text?.trim().orEmpty().take(72)
        val summary = listOf(cleanTitle, cleanText)
            .filter { it.isNotBlank() }
            .joinToString(" • ")
        if (summary.isBlank()) {
            return false
        }

        val appCtx = context.applicationContext ?: context
        val channelSupported = hasBroadcastReceiverForAction(appCtx, ACTION_ANDROID_CAR_CLUSTER_NAV) ||
            hasBroadcastReceiverForAction(appCtx, ACTION_CLUSTER_NAV_UPDATE)

        val dispatched = if (channelSupported) {
            runCatching {
                val intent = Intent(ACTION_CLUSTER_NAV_UPDATE).apply {
                    putExtra("navigator_package", pkg)
                    putExtra("title", cleanTitle)
                    putExtra("text", cleanText)
                    putExtra("summary", summary)
                }
                appCtx.sendBroadcast(intent)
                true
            }.getOrDefault(false)
        } else {
            false
        }

        val nowMs = System.currentTimeMillis()
        _status.value = _status.value.copy(
            enabled = true,
            channelAvailable = channelSupported,
            activeNavigatorPackage = pkg,
            lastManeuverSummary = summary,
            lastDispatchedEpochMs = nowMs,
            lastStatusDetail = if (dispatched) {
                "Передано на мост ($pkg): $summary"
            } else {
                "Приборка не поддерживается системой — данные навигатора ($pkg) проигнорированы без сбоя"
            }
        )
        return dispatched
    }

    private fun hasBroadcastReceiverForAction(context: Context, action: String): Boolean {
        return runCatching {
            val pm = context.packageManager
            val queryIntent = Intent(action)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryBroadcastReceivers(
                    queryIntent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryBroadcastReceivers(queryIntent, 0)
            }
            resolved.isNotEmpty()
        }.getOrDefault(false)
    }
}
