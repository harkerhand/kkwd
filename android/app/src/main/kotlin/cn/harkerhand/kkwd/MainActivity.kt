package cn.harkerhand.kkwd

import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.harkerhand.kkwd.ui.KkwdApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 使用 AndroidX 的默认边到边配置，兼容 Android 15 和 HyperOS 的手势导航。
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 去掉三键导航模式下系统自动添加的导航栏遮罩。
            window.isNavigationBarContrastEnforced = false
        }

        // HyperOS 对小白条沉浸仍区分手势导航和经典三键导航：
        // 手势模式需要显式打开 translucent navigation，三键模式则关闭它。
        if (isXiaomiDevice()) {
            if (isThreeButtonNavigation()) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            } else {
                window.addFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            }
        }
        setContent {
            val viewModel: MainViewModel = viewModel()
            KkwdApp(viewModel)
        }
    }

    private fun isThreeButtonNavigation(): Boolean = runCatching {
        // 小米/HyperOS 官方兼容判断：force_fsg_nav_bar=0 表示经典三键导航。
        Settings.Global.getInt(
            contentResolver,
            "force_fsg_nav_bar",
            0,
        ) == 0
    }.getOrDefault(false)

    private fun isXiaomiDevice(): Boolean =
        Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("Xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("Redmi", ignoreCase = true) ||
            Build.BRAND.equals("POCO", ignoreCase = true)
}
