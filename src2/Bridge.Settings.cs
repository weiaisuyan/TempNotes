using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Runtime.Serialization;
using System.Runtime.Serialization.Json;
using System.Text;
using System.Threading;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using TempNotes;

namespace TempNotes2
{
    public partial class Bridge
    {
        /// <summary>
        /// 设置项、调色板、数据根、OCR。
        /// 命中本组的命令返回 true，由 Handle() 收工；不是本组的返回 false 交给下一组。
        /// </summary>
        private bool HandleSettingCommand(string cmd, string[] p, string raw)
        {
            if (cmd == "palette")
            {
                    if (p.Length > 1)
                    {
                        int idx;
                        if (int.TryParse(p[1], out idx))
                        {
                            _store.Settings.PaletteIndex = idx;
                            _store.SaveSettings();
                            PushPalette();
                        }
                    }
                return true;
            }

            if (cmd == "pickdataroot")
            {
                    PickDataRoot();
                return true;
            }

            if (cmd == "setocr")
            {
                    // setocr|引擎(space/baidu/system)|urlencoded apiKey|urlencoded secret|urlencoded spaceKey
                    if (p.Length > 1)
                    {
                        string eng = p[1] ?? "space";
                        if (eng != "space" && eng != "baidu" && eng != "system") eng = "space";
                        _store.Settings.OcrEngine = eng;
                        // 空值 = 不修改。前端已经不再回显已存的 key，
                        // 用户打开设置直接点保存时不能把 key 清掉。
                        if (p.Length > 2 && p[2].Length > 0) _store.Settings.OcrApiKey = Uri.UnescapeDataString(p[2]);
                        if (p.Length > 3 && p[3].Length > 0) _store.Settings.OcrSecret = Uri.UnescapeDataString(p[3]);
                        if (p.Length > 4 && p[4].Length > 0) _store.Settings.OcrSpaceKey = Uri.UnescapeDataString(p[4]);
                        _store.SaveSettings();
                        PushState();
                        Hint("截图识别引擎：" + (eng == "baidu" ? "百度 OCR" : eng == "space" ? "OCR.space" : "系统自带"));
                    }
                return true;
            }

            if (cmd == "ocrtest")
            {
                    // 网络测试绝不能跑在 UI 线程：百度最多等 15 秒、OCR.space 最多 30 秒，
                    // 同步跑就是整个窗口卡死。这里丢到后台线程，结果回投 UI。
                    var st1 = _store.Settings;
                    string eng = st1.OcrEngine, ak = st1.OcrApiKey, sk = st1.OcrSecret, space = st1.OcrSpaceKey;
                    Hint("正在测试，请稍候…");
                    var testThread = new Thread(() =>
                    {
                        string msg;
                        try
                        {
                            if (eng == "baidu") msg = OcrHelper.TestBaidu(ak, sk);
                            else if (eng == "space") msg = OcrHelper.TestOcrSpace(space);
                            else msg = "当前是系统自带 OCR（离线，无需测试）";
                        }
                        catch (Exception ex) { msg = "测试失败：" + ex.Message; }
                        Action apply = () =>
                        {
                            Hint(msg);
                            _log("OCR 测试：" + msg);
                        };
                        if (OnUiThread != null) { try { OnUiThread(apply); } catch { } }
                        else { try { apply(); } catch { } }
                    })
                    { IsBackground = true, Name = "TempNotesOcrTest" };
                    testThread.Start();
                return true;
            }

            return false;
        }
    }
}
