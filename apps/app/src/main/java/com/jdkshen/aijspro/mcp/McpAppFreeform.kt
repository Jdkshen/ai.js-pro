package com.jdkshen.aijspro.mcp

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import com.google.gson.JsonObject
import java.math.BigDecimal
import kotlin.math.roundToInt

/** A launch request for the system's primary display. Android owns the resulting window. */
internal object McpAppFreeform {
    private const val FREEFORM_WINDOWING_MODE = 5
    private const val LAUNCH_WINDOWING_MODE_KEY = "android.activity.windowingMode"

    fun launch(context: Context, args: JsonObject): JsonObject {
        val request = McpFreeformRequest.parse(args)
        try {
            val screen = screenBounds(context)
            val bounds = request.resolveBounds(screen)
            val pm = context.packageManager
            val intent = resolveIntent(pm, request)
            val options = when (request.animation) {
                "none" -> ActivityOptions.makeCustomAnimation(context, 0, 0)
                "fade" -> ActivityOptions.makeCustomAnimation(context, android.R.anim.fade_in, android.R.anim.fade_out)
                "slide" -> ActivityOptions.makeCustomAnimation(context, android.R.anim.slide_in_left, android.R.anim.slide_out_right)
                else -> ActivityOptions.makeBasic()
            }
            options.setLaunchBounds(Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))
            // ActivityOptions serializes the requested windowing mode under this key.
            // The window manager still decides whether to apply the mode and bounds.
            val optionsBundle = options.toBundle()
                ?: throw ToolkitException("FREEFORM_API_UNAVAILABLE", "无法生成自由窗口启动选项。")
            optionsBundle.putInt(LAUNCH_WINDOWING_MODE_KEY, FREEFORM_WINDOWING_MODE)
            val component = intent.component?.flattenToShortString()
            val featureDeclared = pm.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
            context.startActivity(intent, optionsBundle)
            return ToolkitIo.json(
                "status" to "REQUESTED",
                "backend" to "app",
                "packageName" to request.packageName,
                "component" to component,
                "requestedWindowingMode" to FREEFORM_WINDOWING_MODE,
                "requestedBounds" to bounds.asList(),
                "requestedAnimation" to request.animation,
                "displayBounds" to screen.asList(),
                "featureDeclared" to featureDeclared,
                "runtimeVerified" to false,
                "actualWindowingMode" to null,
                "actualBounds" to null,
            )
        } catch (error: ToolkitException) {
            throw error
        } catch (error: ActivityNotFoundException) {
            throw ToolkitException("COMPONENT_UNAVAILABLE", "目标 Activity 当前不可启动。${error.describe()}", "activity")
        } catch (error: SecurityException) {
            throw ToolkitException("LAUNCH_DENIED", "系统拒绝启动。${error.describe()}", "activity")
        } catch (error: RuntimeException) {
            throw ToolkitException("LAUNCH_FAILED", "启动自由窗口时发生异常。${error.describe()}")
        }
    }

    private fun resolveIntent(pm: PackageManager, request: McpFreeformRequest): Intent {
        val app = try {
            pm.getApplicationInfo(request.packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: PackageManager.NameNotFoundException) {
            throw ToolkitException("PACKAGE_UNAVAILABLE", "目标包未安装或对当前进程不可见。", "packageName")
        }
        if (!isEnabled(app.enabled, pm.getApplicationEnabledSetting(request.packageName))) {
            throw ToolkitException("COMPONENT_UNAVAILABLE", "目标应用已禁用。", "packageName")
        }
        val intent = if (request.activityClass != null) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(request.packageName, request.activityClass))
        } else {
            pm.getLaunchIntentForPackage(request.packageName)
                ?: throw ToolkitException("NO_LAUNCH_ENTRY", "应用没有可用的默认启动入口。", "packageName")
        }
        val component = intent.component
        if (component == null || component.packageName != request.packageName) {
            throw ToolkitException("COMPONENT_UNAVAILABLE", "无法验证目标 Activity 属于指定的包。", "activity")
        }
        val activity = try {
            pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: PackageManager.NameNotFoundException) {
            throw ToolkitException("COMPONENT_UNAVAILABLE", "目标 Activity 不存在或不可见。", "activity")
        }
        if (!activity.exported || !isEnabled(activity.enabled, pm.getComponentEnabledSetting(component))) {
            throw ToolkitException("COMPONENT_UNAVAILABLE", "目标 Activity 已禁用或未导出。", "activity")
        }
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        return intent
    }

    private fun isEnabled(manifestEnabled: Boolean, setting: Int): Boolean = when (setting) {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestEnabled
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        else -> false
    }

    @Suppress("DEPRECATION")
    private fun screenBounds(context: Context): McpFreeformBounds {
        // Display#getRealSize uses the display's current rotation. Context displayMetrics can
        // instead describe only a foreground window in multi-window mode.
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: throw ToolkitException("DISPLAY_UNAVAILABLE", "无法读取主显示器。")
        val size = Point().also(display::getRealSize)
        if (size.x <= 0 || size.y <= 0) {
            throw ToolkitException("DISPLAY_UNAVAILABLE", "主显示器尺寸无效。")
        }
        return McpFreeformBounds(0, 0, size.x, size.y)
    }

    private fun Throwable.describe(): String =
        (javaClass.simpleName + message?.takeIf(String::isNotBlank)?.let { " $it" }.orEmpty()).take(300)
}

internal data class McpFreeformBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun asList() = listOf(left, top, right, bottom)
}

/** Validation shared with JVM tests. No device work happens while parsing. */
internal class McpFreeformRequest private constructor(
    val packageName: String,
    val activityClass: String?,
    val animation: String,
    private val coordinates: List<BigDecimal>,
    private val pixels: Boolean,
) {
    fun resolveBounds(screen: McpFreeformBounds): McpFreeformBounds {
        val values = if (pixels) coordinates.map(BigDecimal::intValueExact) else {
            val width = screen.right - screen.left
            val height = screen.bottom - screen.top
            coordinates.mapIndexed { index, value ->
                if (index % 2 == 0) screen.left + (value.toDouble() * width).roundToInt()
                else screen.top + (value.toDouble() * height).roundToInt()
            }
        }
        val (left, top, right, bottom) = values
        if (left < screen.left || top < screen.top || right > screen.right || bottom > screen.bottom ||
            left >= right || top >= bottom
        ) invalid("bounds", "窗口边界必须在当前主显示器内，且具有正宽和正高。")
        return McpFreeformBounds(left, top, right, bottom)
    }

    companion object {
        private val fields = setOf("packageName", "activity", "bounds", "boundsUnit", "preset", "animation")
        private val presets = mapOf(
            "portrait" to listOf(0.20, 0.10, 0.82, 0.72),
            "reading" to listOf(0.08, 0.14, 0.92, 0.86),
            "video" to listOf(0.05, 0.08, 0.95, 0.48),
            "mini" to listOf(0.62, 0.65, 0.96, 0.82),
        ).mapValues { (_, ratios) -> ratios.map(BigDecimal::valueOf) }
        val presetNames: Set<String> get() = presets.keys
        val animationNames = setOf("system", "none", "fade", "slide")
        val unitNames = setOf("ratio", "px")

        fun parse(args: JsonObject): McpFreeformRequest {
            args.keySet().firstOrNull { it !in fields }?.let { invalid(it, "未知参数。") }
            val rawPackage = args.strictString("packageName") ?: invalid("packageName", "缺少 packageName。")
            val packageName = try {
                McpAppTools.normalizePackageName(rawPackage)
            } catch (error: IllegalArgumentException) {
                invalid("packageName", error.message.orEmpty())
            }
            val activity = args.strictString("activity")?.let { activityClass(packageName, it) }
            val unit = args.strictString("boundsUnit") ?: "ratio"
            if (unit !in unitNames) invalid("boundsUnit", "boundsUnit 必须是 ratio 或 px。")
            val animation = args.strictString("animation") ?: "system"
            if (animation !in animationNames) invalid("animation", "animation 必须是 system、none、fade 或 slide。")
            val preset = args.strictString("preset")
            val bounds = args.get("bounds")
            if (bounds != null && preset != null) invalid("preset", "preset 和 bounds 只能指定其中一个。")
            if (unit == "px" && bounds == null) invalid("bounds", "使用 px 时必须提供 bounds。")
            val values = if (bounds == null) {
                presets[preset ?: "portrait"] ?: invalid("preset", "未知的窗口预设。")
            } else {
                if (!bounds.isJsonArray || bounds.asJsonArray.size() != 4) {
                    invalid("bounds", "bounds 必须是 [left, top, right, bottom] 四项数组。")
                }
                bounds.asJsonArray.map { value ->
                    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber || !value.asDouble.isFinite()) {
                        invalid("bounds", "bounds 仅接受有限数值。")
                    }
                    val number = try {
                        value.asBigDecimal
                    } catch (_: NumberFormatException) {
                        invalid("bounds", "bounds 仅接受有限数值。")
                    }
                    if (unit == "px") {
                        try {
                            if (number.intValueExact() < 0) invalid("bounds", "像素坐标必须为非负整数。")
                        } catch (_: ArithmeticException) {
                            invalid("bounds", "像素坐标必须为非负整数。")
                        }
                    } else if (number < BigDecimal.ZERO || number > BigDecimal.ONE) {
                        invalid("bounds", "比例坐标必须在 0 到 1 之间。")
                    }
                    number
                }
            }
            if (values[0] >= values[2] || values[1] >= values[3]) {
                invalid("bounds", "left 必须小于 right，top 必须小于 bottom。")
            }
            return McpFreeformRequest(packageName, activity, animation, values, unit == "px")
        }

        private fun activityClass(packageName: String, raw: String): String {
            val separator = raw.indexOf('/')
            if (separator >= 0 && raw.substring(0, separator) != packageName) {
                invalid("activity", "Activity 组件必须属于 packageName。")
            }
            val name = raw.substring(separator + 1)
            val className = if (name.startsWith(".")) packageName + name else name
            if ('.' !in className || className.split('.').any { part ->
                    part.isEmpty() || !Character.isJavaIdentifierStart(part[0]) ||
                        part.drop(1).any { !Character.isJavaIdentifierPart(it) }
                }
            ) invalid("activity", "Activity 使用 .MainActivity 简写或完整类名。")
            return className
        }

        private fun JsonObject.strictString(key: String): String? {
            val value = get(key) ?: return null
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString || value.asString.isBlank()) {
                invalid(key, "参数必须是非空字符串。")
            }
            return value.asString
        }

        private fun invalid(argument: String, message: String): Nothing =
            throw ToolkitException("INVALID_ARGUMENT", message, argument)
    }
}
