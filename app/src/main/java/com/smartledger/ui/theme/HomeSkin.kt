package com.smartledger.ui.theme

import android.content.SharedPreferences
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

enum class HomeSkin(val id: String, val title: String, val subtitle: String) {
    GALAXY("galaxy", "璀璨银河系", "实时 3D 星河 · 星球环绕"),
    LAVENDER_CASTLE("lavender_castle", "薰衣草之城", "午后薰衣草花海 · 风中的信笺"),
    CUSTOM_PHOTO("custom_photo", "自定义相册", "导入相册照片 · 账单常显");

    companion object {
        fun fromId(raw: String?): HomeSkin = entries.firstOrNull { it.id == raw } ?: GALAXY
    }
}

internal fun HomeSkin.alwaysShowBills(): Boolean = this == HomeSkin.CUSTOM_PHOTO

object SkinManager {
    const val KEY = "home_skin"
    private val current = mutableStateOf(HomeSkin.GALAXY)
    val skin: State<HomeSkin> = current
    private val customPhotoAvailable = mutableStateOf(false)
    val hasCustomPhoto: State<Boolean> = customPhotoAvailable
    private val photoVersion = mutableIntStateOf(0)
    val customPhotoVersion: State<Int> = photoVersion
    private var preferences: SharedPreferences? = null

    fun init(skin: HomeSkin, preferences: SharedPreferences? = null, hasCustomPhoto: Boolean = false) {
        this.preferences = preferences
        customPhotoAvailable.value = hasCustomPhoto
        current.value = if (skin == HomeSkin.CUSTOM_PHOTO && !hasCustomPhoto) HomeSkin.GALAXY else skin
    }

    fun notifyCustomPhotoUpdated(available: Boolean) {
        customPhotoAvailable.value = available
        photoVersion.intValue++
    }

    fun setSkin(skin: HomeSkin) {
        current.value = skin
        preferences?.edit()?.putString(KEY, skin.id)?.apply()
    }
}

internal fun systemBarPolarity(onHome: Boolean, skin: HomeSkin, isDark: Boolean): Pair<Boolean, Boolean> =
    if (!onHome) !isDark to !isDark else when (skin) {
        HomeSkin.GALAXY, HomeSkin.CUSTOM_PHOTO -> false to false
        HomeSkin.LAVENDER_CASTLE -> true to false
    }
