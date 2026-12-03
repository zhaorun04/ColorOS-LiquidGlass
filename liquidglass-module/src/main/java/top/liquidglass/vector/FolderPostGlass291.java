package top.liquidglass.vector;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * V291：文件夹玻璃绘制阶段开关。
 *
 * 真机实测：文件夹的 OEM preview 背景（mBackground / GradientDrawable）在
 * FolderIcon.dispatchDraw 的子 View 绘制阶段才落到画布上，而模块当前把玻璃画在
 * children 之前（HookEntry 7557 "backgroundAlreadyDrawn=true"），于是玻璃被
 * OEM 预览背景盖住 —— 这就是"文件夹看不到液态玻璃"的直接原因。
 *
 * HookEntry 里早就有为这种场景写好的 drawPostDispatchRefractionIconSafe()：
 * 在 children 之后绘制，并 clipOut 掉图标子 View 区域避免盖住图标。但它一直没有
 * 调用点（死代码）。本类只负责给出开关，让它按需生效。
 *
 * 开关（默认关闭，A/B）
 *   settings put global liquidglass_folder_post_glass_291 1
 */
public final class FolderPostGlass291 {
    private static final String KEY = "liquidglass_folder_post_glass_291";
    private static long lastRead = 0L;
    private static boolean cached = false;

    private FolderPostGlass291() {}

    public static boolean enabled(Context c) {
        long now = SystemClock.uptimeMillis();
        if (now - lastRead >= 1000L) {
            lastRead = now;
            try {
                cached = Settings.Global.getInt(c.getContentResolver(), KEY, 0) == 1;
            } catch (Throwable t) {
                cached = false;
            }
        }
        return cached;
    }
}
