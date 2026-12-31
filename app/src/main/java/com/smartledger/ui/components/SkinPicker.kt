package com.smartledger.ui.components

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.ui.home.CosmicPalette
import com.smartledger.ui.theme.CustomPhotoStore
import com.smartledger.ui.theme.HomeSkin
import com.smartledger.ui.theme.LocalExtendedColors
import com.smartledger.ui.theme.SkinManager
import com.smartledger.ui.theme.isLedgerDarkTheme
import com.smartledger.ui.theme.lavenderLight
import com.smartledger.ui.theme.ledgerDark
import com.smartledger.ui.theme.ledgerLight

internal class PhotoPicker(val busy: Boolean, val importing: Boolean, val launch: () -> Unit)

/** Register in the owning dialog or stage, never in the transient dropdown content. */
@Composable
internal fun rememberPhotoPicker(onImported: () -> Unit = {}): PhotoPicker {
    val context = LocalContext.current.applicationContext
    val onSuccess by rememberUpdatedState(onImported)
    var picking by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<Uri?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        picking = false
        pending = uri
    }
    fun showError() {
        Toast.makeText(context, "照片导入失败，请换一张重试", Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(pending) {
        val uri = pending ?: return@LaunchedEffect
        val result = CustomPhotoStore.importFromUri(context, uri)
        pending = null
        if (result.isSuccess) {
            SkinManager.notifyCustomPhotoUpdated(true)
            SkinManager.setSkin(HomeSkin.CUSTOM_PHOTO)
            Toast.makeText(context, "背景照片已更新", Toast.LENGTH_SHORT).show()
            onSuccess()
        } else showError()
    }
    return PhotoPicker(busy = picking || pending != null, importing = pending != null) {
        if (!picking && pending == null) {
            picking = true
            try {
                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: ActivityNotFoundException) {
                picking = false
                showError()
            } catch (_: SecurityException) {
                picking = false
                showError()
            }
        }
    }
}

@Composable
internal fun SkinPicker(onDismiss: () -> Unit) {
    val current by SkinManager.skin
    val picker = rememberPhotoPicker(onImported = onDismiss)
    val hasPhoto by SkinManager.hasCustomPhoto
    val context = LocalContext.current
    val thumbnail by produceState<ImageBitmap?>(null, SkinManager.customPhotoVersion.value, hasPhoto) {
        value = if (hasPhoto) CustomPhotoStore.loadThumbnail(context)?.asImageBitmap() else null
    }
    val colors = when (current) {
        HomeSkin.GALAXY -> ledgerDark.copy(surface = CosmicPalette.GlassCardElevated)
        HomeSkin.LAVENDER_CASTLE -> lavenderLight
        HomeSkin.CUSTOM_PHOTO -> if (isLedgerDarkTheme()) ledgerDark else ledgerLight
    }
    CompositionLocalProvider(LocalExtendedColors provides colors) {
        SmartLedgerDialog(onDismissRequest = { if (!picker.busy) onDismiss() },
            dismissText = if (picker.busy) "" else "取消", title = "切换皮肤", scrollable = true) {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HomeSkin.entries.forEach { skin ->
                    val selected = current == skin
                    val photo = skin == HomeSkin.CUSTOM_PHOTO
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(if (selected) colors.accentDim else Color.Transparent)
                            .selectable(selected, enabled = !picker.busy, role = Role.RadioButton) {
                                if (photo && !hasPhoto) picker.launch()
                                else {
                                    SkinManager.setSkin(skin)
                                    onDismiss()
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Box {
                            SkinAvatar(skin, thumbnail)
                            if (selected) Icon(Icons.Outlined.Check, null,
                                Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp)
                                    .size(17.dp).background(colors.surface, CircleShape).padding(1.dp),
                                tint = colors.accent)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(skin.title, color = colors.foreground, fontWeight = FontWeight.SemiBold)
                            Text(skin.subtitle, color = colors.foregroundSecondary, fontSize = 12.sp, lineHeight = 17.sp)
                        }
                        if (photo && picker.importing) {
                            CircularProgressIndicator(Modifier.size(22.dp), color = colors.accent, strokeWidth = 2.dp)
                        } else if (photo && hasPhoto) {
                            Text("更换照片", color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(CircleShape)
                                    .background(if (selected) colors.surface else colors.accentDim)
                                    .clickable(enabled = !picker.busy, role = Role.Button, onClick = picker.launch)
                                    .padding(horizontal = 10.dp, vertical = 7.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SkinAvatar(skin: HomeSkin, thumbnail: ImageBitmap?) {
    val (sky, icon) = when (skin) {
        HomeSkin.GALAXY -> listOf(Color(0xFF435187), Color(0xFF080D2A)) to Icons.Outlined.NightsStay
        HomeSkin.LAVENDER_CASTLE -> listOf(Color(0xFF68B5FF), Color(0xFF8957D6)) to Icons.Outlined.LocalFlorist
        HomeSkin.CUSTOM_PHOTO -> listOf(Color(0xFF8993BB), Color(0xFF514373)) to Icons.Outlined.PhotoLibrary
    }
    Box(Modifier.size(38.dp).clip(CircleShape).background(Brush.verticalGradient(sky)),
        contentAlignment = Alignment.Center) {
        if (skin == HomeSkin.CUSTOM_PHOTO && thumbnail != null) {
            Image(thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else Icon(icon, null, tint = if (skin == HomeSkin.GALAXY) CosmicPalette.SunGold else Color.White)
    }
}
