package com.weiai.suiji

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity

/**
 * 承接 msauth://com.weiai.suiji/... 的登录回调。
 * 透明无界面：换到 token 后立刻关闭，让 MainActivity 回到前台（它会在 onResume 里刷新列表）。
 */
class RedirectActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val data = intent?.data
        val oauth = OAuthManager(this)
        val code = data?.getQueryParameter("code")
        val error = data?.getQueryParameter("error_description")
            ?: data?.getQueryParameter("error")

        if (code.isNullOrBlank()) {
            oauth.fail(error ?: "没有拿到授权码")
            finish()
            return
        }

        val state = data?.getQueryParameter("state")
        Thread {
            val message = oauth.exchange(code, state)
            if (message != null) oauth.fail(message)
            Handler(Looper.getMainLooper()).post { finish() }
        }.start()
    }
}
