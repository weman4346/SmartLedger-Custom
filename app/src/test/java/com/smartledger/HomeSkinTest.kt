package com.smartledger

import android.content.SharedPreferences
import com.smartledger.ui.theme.*
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HomeSkinTest {
    @After fun restoreDefault() = SkinManager.init(HomeSkin.GALAXY)

    @Test fun missingUnknownOrMalformedIdsDefaultToGalaxy() {
        listOf(null, "", " ", "lavender", "LAVENDER_CASTLE", "galaxy ", "future").forEach {
            assertEquals(HomeSkin.GALAXY, HomeSkin.fromId(it))
        }
    }

    @Test fun persistedIdsAreUniqueAndStable() {
        assertEquals("galaxy", HomeSkin.GALAXY.id)
        assertEquals("lavender_castle", HomeSkin.LAVENDER_CASTLE.id)
        assertEquals(HomeSkin.CUSTOM_PHOTO, HomeSkin.fromId("custom_photo"))
        HomeSkin.entries.forEach { assertSame(it, HomeSkin.fromId(it.id)) }
    }

    @Test fun onlyGalleryPhotosKeepBillsAwake() {
        assertFalse(HomeSkin.GALAXY.alwaysShowBills())
        assertFalse(HomeSkin.LAVENDER_CASTLE.alwaysShowBills())
        assertTrue(HomeSkin.CUSTOM_PHOTO.alwaysShowBills())
    }

    @Test fun startupRequiresAPrivatePhotoOnlyForThePhotoSkin() {
        SkinManager.init(HomeSkin.CUSTOM_PHOTO, hasCustomPhoto = true)
        assertTrue(SkinManager.hasCustomPhoto.value)
        assertEquals(HomeSkin.CUSTOM_PHOTO, SkinManager.skin.value)
        SkinManager.init(HomeSkin.CUSTOM_PHOTO, hasCustomPhoto = false)
        assertFalse(SkinManager.hasCustomPhoto.value)
        assertEquals(HomeSkin.GALAXY, SkinManager.skin.value)
        SkinManager.init(HomeSkin.LAVENDER_CASTLE, hasCustomPhoto = true)
        assertEquals(HomeSkin.LAVENDER_CASTLE, SkinManager.skin.value)
    }

    @Test fun replacingAnExistingPhotoInvalidatesBothImageReaders() {
        SkinManager.init(HomeSkin.CUSTOM_PHOTO, hasCustomPhoto = true)
        val version = SkinManager.customPhotoVersion
        val before = version.value
        SkinManager.notifyCustomPhotoUpdated(true)
        assertTrue(SkinManager.hasCustomPhoto.value)
        assertEquals(before + 1, version.value)
        SkinManager.notifyCustomPhotoUpdated(false)
        assertFalse(SkinManager.hasCustomPhoto.value)
        assertEquals(before + 2, version.value)
    }

    @Test fun initAndBothSwitchDirectionsUseOneObservableState() {
        val observed = SkinManager.skin
        SkinManager.init(HomeSkin.fromId("lavender_castle"))
        assertEquals(HomeSkin.LAVENDER_CASTLE, observed.value)
        SkinManager.setSkin(HomeSkin.GALAXY)
        assertEquals(HomeSkin.GALAXY, observed.value)
        SkinManager.setSkin(HomeSkin.LAVENDER_CASTLE)
        assertSame(observed, SkinManager.skin)
        assertEquals(HomeSkin.LAVENDER_CASTLE, observed.value)
    }

    @Test fun bothSelectorsPersistAStableIdWithoutBlockingTheCaller() {
        val saved = mutableMapOf<String, String>()
        var applied = 0
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) {
            self, method, args ->
            when (method.name) {
                "putString" -> { saved[args[0] as String] = args[1] as String; self }
                "apply" -> { applied++; null }
                else -> error("Unexpected editor operation ${method.name}")
            }
        }
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) {
            _, method, _ ->
            check(method.name == "edit")
            editor
        } as SharedPreferences
        SkinManager.init(HomeSkin.GALAXY, prefs)
        assertTrue(saved.isEmpty())
        SkinManager.setSkin(HomeSkin.LAVENDER_CASTLE)
        assertEquals("lavender_castle", saved["home_skin"])
        SkinManager.setSkin(HomeSkin.GALAXY)
        assertEquals("galaxy", saved["home_skin"])
        SkinManager.notifyCustomPhotoUpdated(true)
        SkinManager.setSkin(HomeSkin.CUSTOM_PHOTO)
        assertEquals("custom_photo", saved["home_skin"])
        assertEquals(3, applied)
    }

    @Test fun homeBarsFollowTheArtworkAndOtherBarsFollowLightAndDarkMode() {
        for (dark in listOf(true, false)) {
            assertEquals(false to false, systemBarPolarity(true, HomeSkin.GALAXY, dark))
            assertEquals(true to false, systemBarPolarity(true, HomeSkin.LAVENDER_CASTLE, dark))
            assertEquals(false to false, systemBarPolarity(true, HomeSkin.CUSTOM_PHOTO, dark))
            for (skin in HomeSkin.entries) {
                assertEquals(!dark to !dark, systemBarPolarity(false, skin, dark))
            }
        }
    }
}
