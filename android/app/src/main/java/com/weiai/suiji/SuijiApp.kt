package com.weiai.suiji

import android.app.Application

/**
 * 全局兜底：未捕获异常先落盘再交给系统。
 * 只记录、不吞 —— 进程该退还是退，但现场留下了。
 */
class SuijiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 附件下载队列先加载：进程被杀前没下完的，回到前台后会自动接上
        DownloadCenter.init(this)
        // 后台定时刷新兜底：系统 JobScheduler 每 15 分钟有网就跑一次（不保证准点）
        BackgroundSync.schedule(this)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // 除了落盘，再往 logcat 打一份堆栈：插着数据线时能直接抓到完整栈，
            // 不用等下次启动从顶部提示里猜是哪种异常。
            runCatching { android.util.Log.e("SuijiCrash", "未捕获异常", e) }
            runCatching { Diag.writeCrash(this, e) }
            if (prev != null) prev.uncaughtException(t, e) else System.exit(1)
        }
        Diag.mark("Application 启动")
    }
}
