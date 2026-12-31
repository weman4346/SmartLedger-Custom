package com.smartledger.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.service.AiCategoryClassifier
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.AiConfigStore
import com.smartledger.util.FxRates
import com.smartledger.util.OverlayPrefs
import kotlinx.coroutines.launch

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Card(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)
            .border(0.5.dp, SmartLedgerColors.border, shape),
        shape = shape, colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface),
        content = content
    )
}

@Composable
internal fun OverlaySettings() {
    val context = LocalContext.current
    val prefs = remember { OverlayPrefs(context) }
    var enabled by remember { mutableStateOf(prefs.enabled) }
    var seconds by remember { mutableIntStateOf(prefs.autoDismissSeconds) }
    SettingsCard {
        SwitchItem("自动记账后显示悬浮窗", "轻触暂停倒计时，可改分类或撤销。关闭后改用本地通知。", enabled) {
            enabled = it
            prefs.enabled = it
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (value in 3..5) {
                FilterChip(selected = value == seconds, enabled = enabled,
                    onClick = { seconds = value; prefs.autoDismissSeconds = value },
                    label = { Text("${value}秒") }, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun RateSettings() {
    val context = LocalContext.current
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("每 1 单位外币折合人民币（CNY）。修改即时生效，仅用于新账单。", fontSize = 13.sp,
                color = SmartLedgerColors.fgSecondary)
            listOf("USD", "HKD", "EUR", "GBP", "JPY").chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { code ->
                        var text by remember { mutableStateOf(FxRates.getRate(context, code).toString()) }
                        val valid = text.toDoubleOrNull()?.let { it > 0 && it.isFinite() } == true
                        OutlinedTextField(
                            value = text, onValueChange = { input ->
                                if (input.length <= 14 && input.all { it.isDigit() || it == '.' }) {
                                    text = input
                                    input.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
                                        ?.let { FxRates.setRate(context, code, it) }
                                }
                            },
                            label = { Text("$code → CNY") }, singleLine = true,
                            isError = !valid, supportingText = if (valid) null else ({ Text("请输入正数") }),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AiSettings() {
    val context = LocalContext.current
    var saved by remember { mutableStateOf(AiConfigStore.load(context)) }
    var draft by remember { mutableStateOf(saved) }
    var visible by remember { mutableStateOf(false) }
    var result by remember(draft) { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val validUrl = AiCategoryClassifier.isAllowedBaseUrl(draft.baseUrl)
    val ready = validUrl && draft.apiKey.isNotBlank() && draft.model.isNotBlank()
    fun save(enabled: Boolean) {
        AiConfigStore.save(context, draft.copy(enabled = enabled))
        saved = AiConfigStore.load(context)
        draft = saved
    }

    SettingsCard {
        SwitchItem("AI 自动分类", "默认关闭。仅在开启且本地词库未命中时，向你填写的地址发送商户名与金额，绝不上传完整短信或卡号。",
            saved.enabled) { enabled ->
            when {
                !enabled -> {
                    saved = saved.copy(enabled = false)
                    draft = draft.copy(enabled = false)
                    AiConfigStore.save(context, saved)
                }
                ready -> save(true)
                else -> result = "请先填写有效的接口地址、密钥和模型"
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("另含支付方式、币种和候选分类。密钥保存在本机，测试连接只发送测试提示。",
                fontSize = 13.sp, color = SmartLedgerColors.fgSecondary)
            OutlinedTextField(value = draft.baseUrl, onValueChange = { draft = draft.copy(baseUrl = it) },
                label = { Text("Base URL") }, singleLine = true, isError = !validUrl,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = { Text("仅 HTTPS 或本机 localhost / 127.0.0.1") },
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = draft.apiKey, onValueChange = { draft = draft.copy(apiKey = it) },
                label = { Text("API Key") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { visible = !visible }) {
                        Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            if (visible) "隐藏密钥" else "显示密钥")
                    }
                }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = draft.model, onValueChange = { draft = draft.copy(model = it) },
                label = { Text("模型") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                OutlinedButton(enabled = ready && !testing, onClick = {
                    val config = draft
                    testing = true
                    scope.launch {
                        val response = AiCategoryClassifier.testConnection(config)
                        if (draft == config) result = response.fold({ it }, { it.message ?: "连接失败" })
                        testing = false
                    }
                }) { Text(if (testing) "测试中…" else "测试连接") }
                Button(enabled = draft != saved && (!saved.enabled || ready), onClick = { save(saved.enabled) }) {
                    Text("保存配置")
                }
            }
            if (result.isNotEmpty()) Text(result, color = SmartLedgerColors.accent, fontSize = 13.sp)
            if (draft != saved) Text("更改尚未保存。保存配置或开启开关时生效。", color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
        }
    }
}
