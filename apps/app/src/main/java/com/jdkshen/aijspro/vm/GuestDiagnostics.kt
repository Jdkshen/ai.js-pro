package com.jdkshen.aijspro.vm

import android.content.Context
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** A read-only snapshot of the selected guest. Never use host settings or invoke su. */
object GuestDiagnostics {
    class ProbeTimeout(cause: Throwable) : IOException(
        "客体 ADB 已握手，诊断命令超时。Root 身份仍未知，请等系统负载降低后再检测。", cause)

    internal fun probeFailure(error: Throwable, connected: Boolean): Throwable {
        if (!connected) return error
        return if (error is SocketTimeoutException || error is TimeoutException) ProbeTimeout(error) else error
    }

    // A VMOS+ file copy may hold the ADB monitor. Do not queue more probes behind it.
    private fun worker(name: String) = ThreadPoolExecutor(
        0, 1, 15L, TimeUnit.SECONDS, SynchronousQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { task -> Thread(task, "vm-probe-$name") }
    )
    private val vmosWorker = worker("vmos")

    @JvmStatic
    @JvmOverloads
    fun probe(context: Context, backend: String, connectionId: String? = null): Map<String, Any?> {
        val start = System.nanoTime()
        val connection = GuestTransfer.bind(context.applicationContext, backend, connectionId)
        val connected = AtomicBoolean(false)
        val future = try {
            vmosWorker.submit<GuestAdb.ShellResult> {
                connection.use(4L) { adb ->
                    if (Thread.currentThread().isInterrupted) throw SocketTimeoutException("客体诊断已取消")
                    connected.set(true)
                    adb.renewDeadline(start + TimeUnit.SECONDS.toNanos(8))
                    adb.shell(command)
                }
            }
        } catch (_: RejectedExecutionException) {
            throw IOException("已有客体诊断正在等待 ADB，请稍后重试。")
        }
        val response = try {
            future.get(8L, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            if (connected.get()) throw ProbeTimeout(e)
            throw SocketTimeoutException("客体诊断超时，请在客体启动和文件传输完成后重试。")
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw IOException("客体诊断已中断", e)
        } catch (e: ExecutionException) {
            throw probeFailure(e.cause ?: e, connected.get())
        }
        return parse(response) + mapOf("backend" to backend,
            "elapsedMs" to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
    }

    // Fixed commands only. Check settings entry points only once boot is complete.
    internal val command = """
        printf 'uid=%s\n' "$(id -u)"
        if command -v su >/dev/null 2>&1; then echo su=1; else echo su=0; fi
        printf 'cpus=%s\n' "$(getconf _NPROCESSORS_ONLN 2>/dev/null || nproc)"
        while read -r key rest; do
            if [ "${'$'}key" = "MemTotal:" ]; then printf 'MemTotal: %s\n' "${'$'}rest"; break; fi
        done </proc/meminfo
        getprop | {
            boot=
            while read -r key value; do
                case "${'$'}key" in
                    '[ro.product.manufacturer]:') tag=manufacturer ;;
                    '[ro.product.model]:') tag=model ;;
                    '[ro.build.version.release]:') tag=release ;;
                    '[ro.build.version.sdk]:') tag=sdk ;;
                    '[ro.product.cpu.abi]:') tag=abi ;;
                    '[sys.boot_completed]:') tag=boot ;;
                    *) continue ;;
                esac
                value=${'$'}{value#?}
                value=${'$'}{value%?}
                printf '%s=%s\n' "${'$'}tag" "${'$'}value"
                if [ "${'$'}tag" = "boot" ]; then boot=${'$'}value; fi
            done
            if [ "${'$'}boot" = 1 ]; then
                wm size
                wm density
                printf 'cast=%s\n' "$(cmd package resolve-activity --brief -a android.settings.CAST_SETTINGS | tail -n 1)"
                printf 'display=%s\n' "$(cmd package resolve-activity --brief -a android.settings.DISPLAY_SETTINGS | tail -n 1)"
            fi
        }
        echo probe-end
    """.trimIndent()

    internal fun parse(result: GuestAdb.ShellResult): Map<String, Any?> {
        val lines = result.stdout.trimEnd().lines()
        if (result.exitCode != 0 || result.truncated || lines.lastOrNull() != "probe-end") {
            throw IOException("客体 ADB 未返回完整诊断结果。")
        }
        fun value(prefix: String) = lines.singleOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)?.trim()?.takeIf { it.length in 1..160 && it.none(Char::isISOControl) }
        fun number(prefix: String) = value(prefix)?.toIntOrNull()?.takeIf { it > 0 }
        fun flag(prefix: String) = when (value(prefix)) {
            "1" -> true
            "0" -> false
            else -> null
        }
        fun resolved(prefix: String): Boolean? {
            val component = value(prefix) ?: return null
            return when {
                component == "No activity found" -> false
                component.matches(Regex("""[\w.]+/[\w.$]+""")) -> true
                else -> null
            }
        }
        fun size(prefix: String): Pair<Int, Int>? {
            val parts = value(prefix)?.split('x') ?: return null
            if (parts.size != 2) return null
            val w = parts[0].toIntOrNull() ?: return null
            val h = parts[1].toIntOrNull() ?: return null
            return if (w > 0 && h > 0) w to h else null
        }
        val physical = size("Physical size:")
        val density = number("Physical density:")
        val effective = size("Override size:") ?: physical
        val uid = value("uid=")?.toIntOrNull()?.takeIf { it >= 0 }
        val memory = value("MemTotal:")?.takeIf { it.endsWith("kB") }
            ?.removeSuffix("kB")?.trim()?.toLongOrNull()?.takeIf { it >= 1024 }
        return mapOf(
            "adbReady" to true, "shellUid" to uid, "adbRoot" to uid?.let { it == 0 },
            "suPresent" to flag("su="), "model" to value("model="), "manufacturer" to value("manufacturer="),
            "release" to value("release="), "sdk" to number("sdk="), "abi" to value("abi="),
            "width" to effective?.first, "height" to effective?.second, "densityDpi" to (number("Override density:") ?: density),
            "physicalWidth" to physical?.first, "physicalHeight" to physical?.second, "physicalDensityDpi" to density,
            "memoryMiB" to memory?.div(1024L), "cpuCount" to number("cpus="), "bootCompleted" to flag("boot="),
            "castSettingsAvailable" to resolved("cast="), "displaySettingsAvailable" to resolved("display=")
        )
    }
}
