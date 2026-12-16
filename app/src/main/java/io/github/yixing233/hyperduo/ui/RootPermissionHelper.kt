package io.github.yixing233.hyperduo.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.libxposed.service.XposedService
import io.github.yixing233.hyperduo.HyperDuoApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

sealed interface RootCheckResult {
    data object Granted : RootCheckResult
    data class Denied(val detail: String?) : RootCheckResult
}

sealed interface SystemUiRestartResult {
    data object Done : SystemUiRestartResult
    data class Failed(val detail: String?) : SystemUiRestartResult
}

object RootPermissionHelper {
    private const val ROOT_SHELL = "su"
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    fun hasWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS,
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * 直接执行 su 触发 Root 管理器（Magisk / KernelSU / APatch）授权弹窗，
     * 并在获得 Root 后自动为当前应用授予 WRITE_SECURE_SETTINGS，无需手动复制终端命令。
     */
    suspend fun requestRootAndGrantSecureSettings(context: Context): RootCheckResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val cmd = if (hasWriteSecureSettings(context)) {
                    "id"
                } else {
                    "pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"
                }
                val process = ProcessBuilder(ROOT_SHELL, "-c", cmd)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val exit = process.waitFor()
                check(exit == 0) { output.ifBlank { "su exited with code $exit" } }
                RootCheckResult.Granted
            }.getOrElse { err ->
                RootCheckResult.Denied(err.message?.takeIf { it.isNotBlank() })
            }
        }

    /**
     * 通过 Root 权限重启系统界面（SystemUI）。
     * 注意：仅此操作需要 Root，LSPosed 正常读写模块配置本身无需 Root。
     */
    suspend fun restartSystemUi(): SystemUiRestartResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val process = ProcessBuilder(ROOT_SHELL, "-c", "killall $SYSTEM_UI_PACKAGE")
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val exit = process.waitFor()
                check(exit == 0) { output.ifBlank { "su exited with code $exit" } }
                SystemUiRestartResult.Done
            }.getOrElse { err ->
                SystemUiRestartResult.Failed(err.message?.takeIf { it.isNotBlank() })
            }
        }
}

@Composable
internal fun RootAndSystemUiCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var service by remember { mutableStateOf(HyperDuoApp.xposedService) }
    var hasSecure by remember { mutableStateOf(RootPermissionHelper.hasWriteSecureSettings(context)) }
    var rootChecking by remember { mutableStateOf(false) }
    var restartingUi by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val listener: (XposedService?) -> Unit = { service = it }
        HyperDuoApp.addServiceListener(listener)
        onDispose { HyperDuoApp.removeServiceListener(listener) }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = when {
                    service != null -> "LSPosed 已激活（AOSP 状态栏模块 · 调参无需 Root）"
                    hasSecure -> "已取得系统配置权限"
                    else -> "Root 授权与系统界面控制"
                },
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = "无需手动复制终端命令。点击「询问 Root 权限」将直接向 Magisk / KernelSU / APatch 申请授权；LSPosed 模式下修改三合一开关本身无需 Root，仅「重启 System UI」需要 Root。",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            feedback?.let { msg ->
                Text(
                    text = msg,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !rootChecking,
                    onClick = {
                        rootChecking = true
                        scope.launch {
                            when (val res = RootPermissionHelper.requestRootAndGrantSecureSettings(context)) {
                                RootCheckResult.Granted -> {
                                    hasSecure = RootPermissionHelper.hasWriteSecureSettings(context)
                                    feedback = "Root 授权成功"
                                }
                                is RootCheckResult.Denied -> {
                                    feedback = "未获取 Root，请在 Root 管理器内允许本应用${res.detail?.let { "（$it）" }.orEmpty()}"
                                }
                            }
                            rootChecking = false
                        }
                    },
                ) {
                    Text(
                        text = if (rootChecking) "请求中…" else "询问 Root 权限",
                        fontSize = 13.sp,
                    )
                }
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !restartingUi,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    onClick = {
                        restartingUi = true
                        scope.launch {
                            when (val res = RootPermissionHelper.restartSystemUi()) {
                                SystemUiRestartResult.Done -> {
                                    feedback = "系统界面已重启"
                                }
                                is SystemUiRestartResult.Failed -> {
                                    feedback = "重启失败，请先授予 Root 权限${res.detail?.let { "：$it" }.orEmpty()}"
                                }
                            }
                            restartingUi = false
                        }
                    },
                ) {
                    Text(
                        text = if (restartingUi) "重启中…" else "重启 System UI",
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}
