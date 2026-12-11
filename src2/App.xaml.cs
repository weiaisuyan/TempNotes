using System;
using System.IO;
using System.Text;
using System.Windows;
using System.Windows.Threading;

namespace TempNotes2
{
    /// <summary>
    /// 全局异常兜底：以前 App 是空类，任何未捕获异常都直接终止进程，磁盘上不留痕迹。
    /// 现在统一写 crash.log，出问题至少能拿到堆栈。
    /// </summary>
    public partial class App : Application
    {
        public App()
        {
            DispatcherUnhandledException += (s, e) =>
            {
                WriteCrash("UI线程未处理异常：" + e.Exception);
                // 不设 Handled=true：界面状态已经不可信，让进程正常终止，但现场已经留下。
            };
            AppDomain.CurrentDomain.UnhandledException += (s, e) =>
            {
                var ex = e.ExceptionObject as Exception;
                WriteCrash("AppDomain 未处理异常：" + (ex != null ? ex.ToString() : Convert.ToString(e.ExceptionObject)));
            };
            System.Threading.Tasks.TaskScheduler.UnobservedTaskException += (s, e) =>
            {
                WriteCrash("后台任务未观察异常：" + e.Exception);
            };
        }

        private static void WriteCrash(string text)
        {
            try
            {
                string p = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "crash.log");
                try
                {
                    if (File.Exists(p) && new FileInfo(p).Length > 512 * 1024) File.Delete(p);
                }
                catch { }
                File.AppendAllText(p, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff ") + text + Environment.NewLine, Encoding.UTF8);
            }
            catch { }
        }
    }
}
