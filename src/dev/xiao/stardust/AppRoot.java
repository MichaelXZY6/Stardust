package dev.xiao.stardust;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 用 root 跑一条命令（su -c …），只给首次引导用。在后台线程里跑，结果回到主线程。
 * 引导里用它做的事只有三件，命令都是写死的，不拼用户输入：
 *   1. id                                              —— 看 root 给没给
 *   2. 模块管理器的命令行：启用星尘、把微信加进作用域        —— 等于替你在管理器里点那两下
 *   3. am force-stop com.tencent.mm                      —— 强行停止微信，让它带着模块重新启动
 * Magisk 会弹框问给不给；KernelSU、APatch 不弹框，要在它们的管理器里把“星尘”打开。
 */
final class AppRoot {
    private AppRoot() {}

    interface Done {
        /** code：命令的退出码（-1 = 没跑起来 / 超时 / 没有 su）；out：它打印的东西。 */
        void done(int code, String out);
    }

    static void run(final String cmd, final long timeoutMs, final Done cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            int code = -1;
            String out = "";
            Process p = null;
            try {
                p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
                p.getOutputStream().close();
                final InputStream in = p.getInputStream();
                final ByteArrayOutputStream buf = new ByteArrayOutputStream();
                final long end = System.currentTimeMillis() + timeoutMs;
                final byte[] chunk = new byte[4096];
                boolean exited = false;
                while (System.currentTimeMillis() < end) {
                    while (in.available() > 0 && buf.size() < 200000) {
                        final int n = in.read(chunk);
                        if (n <= 0) break;
                        buf.write(chunk, 0, n);
                    }
                    if (exited) break;
                    exited = p.waitFor(60L, TimeUnit.MILLISECONDS);
                }
                if (exited) code = p.exitValue();
                out = buf.toString("UTF-8");
            } catch (Throwable t) {
                out = String.valueOf(t.getMessage());
            } finally {
                if (p != null) p.destroy();
            }
            final int c = code;
            final String o = out;
            main.post(() -> cb.done(c, o));
        }, "stardust-root").start();
    }
}
