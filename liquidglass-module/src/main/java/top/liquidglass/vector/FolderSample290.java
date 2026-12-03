package top.liquidglass.vector;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;

import java.util.WeakHashMap;

/**
 * V290：文件夹玻璃（drawCleanLens219 旧 clean-lens 路径）的采样坐标稳定器。
 *
 * 背景
 * ----
 * 文件夹不是走 Kyant 透镜（KyantLauncherLens270.sampleBridgeAt），而是走
 * HookEntry.drawCleanLens219() + GlassLens191。那里的屏幕坐标来自
 * dynamicScreenPosition()（每帧现算），壁纸帧 REFRACTION_FRAME 却是异步替换的
 * 静态位图。回弹（同一页橡皮筋回位）时每帧只有亚像素位移，坐标与帧不同代，
 * 透镜放大后就表现为"文件夹里的壁纸映射抖动"。
 *
 * 做法
 * ----
 * 1) 慢速沉降冻结：源坐标每帧位移 < ENTER_PX 连续 ENTER_FRAMES 帧就冻住，
 *    > EXIT_PX 连续 EXIT_FRAMES 帧解冻；快速滑动/翻页/首帧走原路径。
 * 2) 帧代对齐：REFRACTION_FRAME 每次被替换就 bump 代数，命中换代的宿主重置
 *    基线（不冻结），避免"旧坐标配新位图"的一帧错位被放大。
 *
 * 只读改写返回值，不动 Compose 状态、不动着色器参数、不动几何。
 *
 * 开关（默认开启，可即时回退）
 * ---------------------------
 *   liquidglass_folder_settle_290     0=关闭 1=开启（冻结）  默认 1
 *   liquidglass_folder_frame_gen_290  0=关闭 1=开启（帧代对齐）默认 1
 */
public final class FolderSample290 {

    private static final String TAG = "FolderSample290";
    private static final String KEY_SETTLE = "liquidglass_folder_settle_290";
    private static final String KEY_GEN = "liquidglass_folder_frame_gen_290";

    private static final float ENTER_PX = 1.0f;
    private static final float EXIT_PX = 2.0f;
    private static final int ENTER_FRAMES = 2;
    private static final int EXIT_FRAMES = 2;

    private static final class State {
        float lastX = Float.NaN, lastY = Float.NaN;
        float holdX, holdY;
        final float[] out = new float[2];
        int slow, fast;
        boolean frozen;
        long gen;
    }

    private static final WeakHashMap<View, State> STATES = new WeakHashMap<View, State>();
    private static volatile long frameGeneration = 1L;
    private static long lastSettingNs = 0L;
    private static boolean settleCache = true;
    private static boolean genCache = true;
    private static long lastLogNs = 0L;
    private static long freezes = 0L, releases = 0L, resyncs = 0L;

    private FolderSample290() {}

    /** REFRACTION_FRAME 被替换时调用（主线程）。 */
    public static void noteFrameReplace() {
        frameGeneration++;
    }

    private static void refreshFlags(Context c, long now) {
        if (now - lastSettingNs < 1_000_000_000L) return;
        lastSettingNs = now;
        try {
            settleCache = Settings.Global.getInt(c.getContentResolver(), KEY_SETTLE, 1) == 1;
            genCache = Settings.Global.getInt(c.getContentResolver(), KEY_GEN, 1) == 1;
        } catch (Throwable t) {
            settleCache = true;
            genCache = true;
        }
    }

    /**
     * @return 可安全读取的 {x,y}；冻结时返回保持值，否则返回入参
     */
    public static float[] stabilize(View host, float x, float y) {
        try {
            if (host == null || !isFinite(x) || !isFinite(y)) return new float[]{x, y};
            final long now = SystemClock.uptimeMillis();
            refreshFlags(host.getContext(), now);
            if (!settleCache && !genCache) return new float[]{x, y};

            State s = STATES.get(host);
            if (s == null) {
                s = new State();
                STATES.put(host, s);
            }

            if (genCache && s.gen != frameGeneration) {
                if (s.gen != 0L) {
                    resyncs++;
                    log(now, "resync", 0f);
                }
                s.gen = frameGeneration;
                s.lastX = x; s.lastY = y;
                s.holdX = x; s.holdY = y;
                s.slow = 0; s.fast = 0; s.frozen = false;
                s.out[0] = x; s.out[1] = y;
                return s.out;
            }

            if (!settleCache) {
                s.frozen = false;
                s.lastX = x; s.lastY = y;
                s.out[0] = x; s.out[1] = y;
                return s.out;
            }

            if (s.lastX != s.lastX) { // NaN baseline
                s.lastX = x; s.lastY = y;
                s.holdX = x; s.holdY = y;
                s.out[0] = x; s.out[1] = y;
                return s.out;
            }

            final float step = Math.max(Math.abs(x - s.lastX), Math.abs(y - s.lastY));

            if (s.frozen) {
                if (step > EXIT_PX) {
                    s.fast++;
                    if (s.fast >= EXIT_FRAMES) {
                        s.frozen = false; s.fast = 0; s.slow = 0;
                        s.holdX = x; s.holdY = y;
                        s.lastX = x; s.lastY = y;
                        releases++;
                        log(now, "release", step);
                        s.out[0] = x; s.out[1] = y;
                        return s.out;
                    }
                } else {
                    s.fast = 0;
                }
                s.lastX = x; s.lastY = y;
                s.out[0] = s.holdX; s.out[1] = s.holdY;
                return s.out;
            }

            if (step < ENTER_PX) {
                s.slow++;
                if (s.slow == ENTER_FRAMES) {
                    s.frozen = true;
                    s.holdX = x; s.holdY = y;
                    freezes++;
                    log(now, "freeze", step);
                }
            } else {
                s.slow = 0;
            }

            s.holdX = x; s.holdY = y;
            s.lastX = x; s.lastY = y;
            s.out[0] = x; s.out[1] = y;
            return s.out;
        } catch (Throwable t) {
            return new float[]{x, y};
        }
    }

    private static boolean isFinite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    private static void log(long now, String what, float step) {
        if (now - lastLogNs < 500L) return;
        lastLogNs = now;
        Log.i(TAG, "KYANT290_SAMPLE what=" + what + " stepPx=" + step
                + " frozen=" + freezes + " released=" + releases
                + " resync=" + resyncs + " gen=" + frameGeneration);
    }
}
