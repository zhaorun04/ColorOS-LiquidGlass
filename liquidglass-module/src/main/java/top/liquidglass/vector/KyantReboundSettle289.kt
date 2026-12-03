package top.liquidglass.vector

import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs

/**
 * V289：回弹（rubber-band 回位）期间的壁纸源坐标稳定器。
 *
 * 背景
 * ----
 * 桌面向左/右滑动但不翻页时，Workspace 走 overscroll 弹性回位。此时宿主每帧只有
 * 亚像素级位移；壁纸源坐标经 PreDraw 计算 → Compose 状态提交 → 下一帧绘制，天然
 * 比原生层晚一帧。文件夹玻璃带透镜放大，把这个"晚一帧"放大成肉眼可见的纹理抖动。
 *
 * 做法
 * ----
 * 只替换"喂给采样的壁纸源坐标"：检测到源坐标进入慢速沉降（每帧位移 < ENTER_PX 连续
 * ENTER_FRAMES 帧）就冻结在最后一次稳定值；检测到重新快速运动（> EXIT_PX 连续
 * EXIT_FRAMES 帧）再解冻。翻页、快速滑动、启动首帧全部走原路径。
 *
 * 开关（默认关闭，纯 A/B）
 * -----------------------
 *   settings put global liquidglass_kyant_rebound_settle_289 1
 * 关闭时 stabilize() 原样返回入参，行为与 V288 逐字节等价。
 *
 * 注意：这是 CPU 绘制回调侧的替换，不代表最终呈现帧，需真机回归确认。
 */
internal object KyantReboundSettle289 {
    private const val KEY = "liquidglass_kyant_rebound_settle_289"
    private const val TAG = "KyantSettle289"

    private const val ENTER_PX = 1.0f
    private const val EXIT_PX = 2.0f
    private const val ENTER_FRAMES = 2
    private const val EXIT_FRAMES = 2

    private class State {
        var lastX = Float.NaN
        var lastY = Float.NaN
        var holdX = 0f
        var holdY = 0f
        var slowFrames = 0
        var fastFrames = 0
        var frozen = false
    }

    private val states = java.util.WeakHashMap<View, State>()
    private var lastSettingNs = 0L
    private var enabledCache = false
    private var lastLogNs = 0L
    private var freezeCount = 0L
    private var releaseCount = 0L

    private fun enabled(anchor: View, now: Long): Boolean {
        if (lastSettingNs == 0L || now - lastSettingNs >= 1_000_000_000L) {
            lastSettingNs = now
            enabledCache = try {
                Settings.Global.getInt(anchor.context.contentResolver, KEY, 0) == 1
            } catch (_: Throwable) { false }
        }
        return enabledCache
    }

    /** @return 冻结时返回保持值，否则原样返回 [p] */
    @JvmStatic
    fun stabilize(anchor: View, p: Offset): Offset {
        try {
            val x = p.x
            val y = p.y
            if (!x.isFinite() || !y.isFinite()) return p

            val now = SystemClock.elapsedRealtimeNanos()
            if (!enabled(anchor, now)) {
                states[anchor]?.let { it.frozen = false; it.lastX = Float.NaN }
                return p
            }

            var s = states[anchor]
            if (s == null) { s = State(); states[anchor] = s }

            if (s.lastX.isNaN()) {
                s.lastX = x; s.lastY = y
                s.holdX = x; s.holdY = y
                s.slowFrames = 0; s.fastFrames = 0
                return p
            }

            val step = maxOf(abs(x - s.lastX), abs(y - s.lastY))

            if (s.frozen) {
                if (step > EXIT_PX) {
                    s.fastFrames++
                    if (s.fastFrames >= EXIT_FRAMES) {
                        s.frozen = false
                        s.fastFrames = 0
                        s.slowFrames = 0
                        s.holdX = x; s.holdY = y
                        s.lastX = x; s.lastY = y
                        releaseCount++
                        log(anchor, now, "release", step)
                        return p
                    }
                } else {
                    s.fastFrames = 0
                }
                s.lastX = x; s.lastY = y
                return Offset(s.holdX, s.holdY)
            }

            if (step < ENTER_PX) {
                s.slowFrames++
                if (s.slowFrames == ENTER_FRAMES) {
                    s.frozen = true
                    s.holdX = x; s.holdY = y
                    freezeCount++
                    log(anchor, now, "freeze", step)
                }
            } else {
                s.slowFrames = 0
            }

            s.holdX = x; s.holdY = y
            s.lastX = x; s.lastY = y
            return p
        } catch (_: Throwable) {
            return p
        }
    }

    private fun log(host: View, now: Long, what: String, step: Float) {
        if (now - lastLogNs < 500_000_000L) return
        lastLogNs = now
        Log.i(TAG, "KYANT289_SETTLE what=$what host=${System.identityHashCode(host)} " +
            "stepPx=$step frozen=$freezeCount released=$releaseCount")
    }
}
