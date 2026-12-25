package com.astrlocal.ai

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.astrlocal.ai.ui.AppRoot
import com.astrlocal.ai.ui.theme.AstrTheme

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // 拒绝不影响聊天/推理，只是机器人常驻通知看不见、后台被杀得更快，
            // 所以这里只记一条日志，不弹窗打扰用户。
            if (!granted) {
                (application as? App)?.container?.engine
                    ?.log("通知权限被拒绝：机器人常驻通知将不可见，可在系统设置里手动开启")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Android 13+ 需要显式授权，否则机器人前台服务的常驻通知不可见
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            try {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (t: Throwable) {
                // 偶发 IllegalStateException（在 onSaveInstanceState 之后 launch）。
                // 不能静默吞掉，写进引擎日志，用户反馈「通知不来」时能对上原因。
                (application as? App)?.container?.engine
                    ?.log("申请通知权限失败：${t::class.simpleName}: ${t.message}")
            }
        }

        val container = (application as App).container
        container.autoLoad()

        setContent {
            AstrTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                ) {
                    AppRoot(container)
                }
            }
        }
    }

    override fun onDestroy() {
        // 用户主动退出（不是旋转/系统回收）时，把 HTTP 服务、机器人、隧道、原生上下文收干净；
        // 否则下次冷启动前那些线程还在后台挂着。
        if (isFinishing) {
            // 退出阶段尽力而为：任何一步抛异常都不该挡住 onDestroy。
            try {
                (application as App).container.shutdown()
            } catch (_: Throwable) {
            }
        }
        super.onDestroy()
    }
}
