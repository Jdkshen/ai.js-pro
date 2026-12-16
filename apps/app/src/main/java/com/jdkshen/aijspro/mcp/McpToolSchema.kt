package com.jdkshen.aijspro.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jdkshen.aijspro.vm.GuestHardware

/** Parameter types shared by the public MCP tool definitions. */
internal object McpToolSchema {
    fun uiStudioSchema(): JsonObject = McpUiStudio.schema()
    fun viewhostControlSchema(): JsonObject = McpViewHostProtocol.schema()
    fun privilegeControlSchema(): JsonObject = objectSchema("action", "host", "port", "provider").apply {
        val p = getAsJsonObject("properties")
        p.add("action", ToolkitIo.json("type" to "string", "default" to "state",
            "enum" to listOf("state", "install", "discover", "activate", "stop", "select")))
        p.add("host", ToolkitIo.json("type" to "string", "default" to "127.0.0.1",
            "description" to "只支持本机数字 IP 地址"))
        p.add("port", ToolkitIo.json("type" to "integer", "minimum" to 1, "maximum" to 65535,
            "description" to "activate 必填无线调试主页的连接端口；不是配对端口"))
        p.add("provider", ToolkitIo.json("type" to "string", "enum" to listOf("internal-adb", "shizuku")))
    }
    fun shellCapabilitiesSchema(): JsonObject = shellHelperSchema()

    fun shellClassifyFailureSchema(): JsonObject =
        shellHelperSchema("command", "output", required = arrayOf("command", "output"))

    private fun shellHelperSchema(vararg names: String, required: Array<String> = emptyArray()): JsonObject =
        objectSchema(*names, "backend", required = required).apply {
            getAsJsonObject("properties").getAsJsonObject("backend").apply {
                add("enum", JsonArray().apply { add("app"); add("shizuku"); add("adb") })
                addProperty("default", "app")
                addProperty("description", "探测所选终端后端的 PATH；Shizuku 不可用时返回 unknown，不回退 app")
            }
        }

    fun nodeScriptCommandSchema(): JsonObject =
        shellHelperSchema("scriptPath", "args", required = arrayOf("scriptPath")).apply {
            getAsJsonObject("properties").add("args", ToolkitIo.json("anyOf" to listOf(
                ToolkitIo.json("type" to "array", "items" to ToolkitIo.json("type" to "string")),
                ToolkitIo.json("type" to "string"), ToolkitIo.json("type" to "null")
            )))
        }

    /** 数组型参数（元素为数字）：坐标点/矩形。 */
    private val numberArrayParams = setOf("point", "rect", "windowPoint1", "screenshotPoint1", "windowPoint2", "screenshotPoint2")

    private val integerParams = setOf(
        "offset", "limit", "maxItems", "maxBytes", "afterId", "afterLogId", "logLimit", "maxLogChars", "timeoutSeconds",
        "olderThanHours", "keepAppliedHours", "maxNodes", "maxDepth", "windowId", "timeoutMillis",
        "quality", "maxWidth", "port", "maxChars", "waitMillis", "x", "y", "x1", "y1", "x2", "y2", "durationMillis", "index", "intervalMillis", "maxResults",
        // task-26：dev_screen_diff 的容差与缩小上限都是整数（否则会被 objSchema 声明成 string）。
        "tolerance", "maxDims",
        // 同类漏网（本次审计发现）：pid 是整数、keepLatest 是整数，之前都落进 string。
        "pid", "keepLatest", "startLine", "endLine"
    )
    private val booleanParams = setOf("reviewOnPhone", "wait", "create", "recursive", "applied", "dataUri", "includeInherited", "eof", "includeSystem", "exact", "details",
        "measureScreenshot", "includeLogs",
        // 反馈 bug#1：withLogs 之前不在本表里 → 被默认声明成 string，客户端传布尔直接被拒，整个功能不可用。
        "withLogs",
        // 同类漏网（本次审计发现）：workspace_cleanup 的两个开关。
        "dryRun", "protectApplied",
        // task-37：get_baseline{refresh} 是布尔开关。
        "refresh")

    fun terminalSchema(): JsonObject = terminalCommandSchema(includeBackend = true).apply {
        getAsJsonObject("properties").add("waitMillis", ToolkitIo.json("type" to "integer", "minimum" to 0,
            "maximum" to 10000, "default" to 0, "description" to "可选短等候；返回已有输出与processActive，后续从nextOffset读取。不是任务执行超时。"))
    }

    fun uiLayoutSchema(): JsonObject = uiWindowSchema("maxNodes", "maxDepth", "timeoutMillis").apply {
        val fields = getAsJsonObject("properties")
        fields.add("maxBytes", ToolkitIo.json("type" to "integer", "minimum" to 1024, "maximum" to 262144,
            "description" to "JSON nodes 数组的 UTF-8 字节预算。超限时保留预算内的节点前缀，原始 XML 单独返回。"))
        listOf("includeXml", "fullAttributes").forEach { fields.add(it, ToolkitIo.json("type" to "boolean", "default" to false)) }
        fields.add("windowsOnly", ToolkitIo.json("type" to "boolean", "default" to false,
            "description" to "仅发现无障碍窗口和目标标识，省略节点与 XML。"))
        fields.add("pageSize", ToolkitIo.json("type" to "integer", "minimum" to 1, "maximum" to 200,
            "description" to "启用节点快照分页；后续用 cursor 传回 nextCursor。"))
        fields.add("cursor", ToolkitIo.json("type" to "string",
            "description" to "上一页返回的 nextCursor，仅在短期保留的同一快照内有效。"))
        listOf("attrs", "classes").forEach { fields.add(it, ToolkitIo.json("type" to "array", "maxItems" to 64,
            "items" to ToolkitIo.json("type" to "string", "minLength" to 1,"maxLength" to 256))) }
    }

    fun captureScreenSchema(): JsonObject = objectSchema(
        "mode", "format", "quality", "dataUri", "maxWidth", "timeoutMillis", "region", "savePath", "saveFormat"
    ).apply {
        getAsJsonObject("properties").add("output", ToolkitIo.json("type" to "string",
            "enum" to listOf("image", "dataUri", "file"),
            "description" to "选择单一图片载体。file 需要 savePath，且只返回文件信息。"))
    }

    fun gestureProbeSchema():JsonObject=objectSchema("action","count","timeoutSeconds","withCallback","intervalMs","reset").apply {
        val p=getAsJsonObject("properties")
        p.add("action",ToolkitIo.json("type" to "string","enum" to listOf("report","stress"),"default" to "report"))
        p.add("count",ToolkitIo.json("type" to "integer","minimum" to 1,"maximum" to 10000,"default" to 100))
        p.add("timeoutSeconds",ToolkitIo.json("type" to "integer","minimum" to 1,"maximum" to 600,"default" to 30))
        p.add("intervalMs",ToolkitIo.json("type" to "integer","minimum" to 0,"maximum" to 2000,"default" to 0))
        p.add("withCallback",ToolkitIo.json("type" to "boolean","default" to true))
        p.add("reset",ToolkitIo.json("type" to "boolean","default" to false))
    }

    fun androidVmSchema(): JsonObject = objectSchema("action", "backend", "instanceId", "sessionId", "memoryMiB", "graphics", "localeMode",
        "resolution", "x", "y", "endX", "endY", "key", "command", "path", "directory", "name", "offset", "limit",
        "show", required = arrayOf("action")).apply {
        val p = getAsJsonObject("properties")
        p.add("action", ToolkitIo.json("type" to "string", "enum" to McpGuestControls.actions))
        p.add("backend", ToolkitIo.json("type" to "string", "enum" to listOf("internal", "vmos"),
            "default" to "internal", "description" to "internal 使用按需下载的 Android 13 ARM64 运行组件 ZIP，无需另装 APK，vmos 使用手机已连接的 VMOS+ Android 15"))
        p.add("memoryMiB", ToolkitIo.json("type" to "integer", "enum" to GuestHardware.memoryOptions, "description" to "内置启动，默认 4096 MiB"))
        p.add("localeMode", ToolkitIo.json("type" to "string", "enum" to GuestHardware.initialLocales,
            "description" to "限 internal 的 create。phone 跟随手机，zh-CN 首次中文优先，image 保留镜像语言。"))
        p.add("graphics", ToolkitIo.json("type" to "string", "enum" to GuestHardware.graphicsOptions,
            "description" to "内置启动渲染模式，默认 auto。以 status.guestGraphics 和 gpu.fallbackReason 为准"))
        p.add("resolution", ToolkitIo.json("type" to "string", "enum" to GuestHardware.resolutions, "description" to "内置启动显示模式。phone 读取启动时的手机完整屏幕像素，status.phoneResolution 可预查，实际以截图为准"))
        p.add("instanceId", ToolkitIo.json("type" to "string", "description" to "来自 status.instances[].id。select/rename/pause/resume 必填，start 可选以确认当前实例"))
        p.add("sessionId", ToolkitIo.json("type" to "string", "description" to "内置客体会话标识。install_apk/files/push/pull 必须传当前 instanceId 和 sessionId。截图后可同时传入点击、按键或滑动"))
        for (field in listOf("x", "y", "endX", "endY")) {
            p.add(field, ToolkitIo.json("type" to "integer", "minimum" to 0, "description" to "客体截图像素"))
        }
        p.add("key", ToolkitIo.json("type" to "string", "enum" to McpGuestControls.keys))
        p.add("command", ToolkitIo.json("type" to "string", "maxLength" to 8192, "description" to "客体 shell 命令"))
        p.add("path", ToolkitIo.json("type" to "string", "description" to "手机 MCP 操作目录内文件。push 和 install_apk 为源，pull 为未占用的目标文件"))
        p.add("directory", ToolkitIo.json("type" to "string", "description" to "仅 vmos，相对客体 Download 的子目录。internal 固定使用 Download/AIjsPro，不传 directory"))
        p.add("name", ToolkitIo.json("type" to "string", "description" to "实例新名称或客体文件名"))
        p.add("offset", ToolkitIo.json("type" to "integer", "minimum" to 0, "maximum" to 20000))
        p.add("limit", ToolkitIo.json("type" to "integer", "minimum" to 1, "maximum" to 200, "description" to "files 默认 32 项，vmos 上限 100 项"))
        p.add("show", ToolkitIo.json("type" to "boolean", "description" to "float 显示或隐藏小窗，不停止虚拟机"))
        add("allOf", JsonArray().apply {
            add(ToolkitIo.json("if" to ToolkitIo.json("required" to listOf("localeMode")),
                "then" to ToolkitIo.json("properties" to ToolkitIo.json(
                    "action" to ToolkitIo.json("const" to "create"), "backend" to ToolkitIo.json("const" to "internal")))))
            for (field in listOf("memoryMiB", "resolution", "graphics")) {
                add(ToolkitIo.json("if" to ToolkitIo.json("required" to listOf(field)),
                    "then" to ToolkitIo.json("properties" to ToolkitIo.json(
                        "action" to ToolkitIo.json("const" to "start"), "backend" to ToolkitIo.json("const" to "internal")))))
            }
            add(ToolkitIo.json("if" to ToolkitIo.json("properties" to ToolkitIo.json(
                "action" to ToolkitIo.json("enum" to McpGuestControls.internalOnly))),
                "then" to ToolkitIo.json("properties" to ToolkitIo.json("backend" to ToolkitIo.json("const" to "internal")))))
            add(ToolkitIo.json("if" to ToolkitIo.json("properties" to ToolkitIo.json(
                "action" to ToolkitIo.json("enum" to McpGuestControls.vmosOnly))),
                "then" to ToolkitIo.json("required" to listOf("backend"),
                    "properties" to ToolkitIo.json("backend" to ToolkitIo.json("const" to "vmos")))))
            add(ToolkitIo.json("if" to ToolkitIo.json("required" to listOf("sessionId")),
                "then" to ToolkitIo.json("properties" to ToolkitIo.json(
                    "action" to ToolkitIo.json("enum" to McpGuestControls.scoped), "backend" to ToolkitIo.json("const" to "internal")))))
            // Missing backend defaults to internal, including the explicit session requirement.
            add(ToolkitIo.json("if" to ToolkitIo.json("properties" to ToolkitIo.json(
                "action" to ToolkitIo.json("enum" to McpGuestControls.transfers),
                "backend" to ToolkitIo.json("const" to "internal"))),
                "then" to ToolkitIo.json("required" to McpGuestControls.identity,
                    "not" to ToolkitIo.json("required" to listOf("directory")))))
            add(ToolkitIo.json("if" to ToolkitIo.json("required" to listOf("backend"),
                "properties" to ToolkitIo.json("backend" to ToolkitIo.json("const" to "vmos"))),
                "then" to ToolkitIo.json("properties" to ToolkitIo.json(
                    "offset" to ToolkitIo.json("maximum" to 499), "limit" to ToolkitIo.json("maximum" to 100)))))
            for ((op, fields) in McpGuestControls.required) {
                add(ToolkitIo.json("if" to ToolkitIo.json("properties" to ToolkitIo.json("action" to ToolkitIo.json("const" to op))),
                    "then" to ToolkitIo.json("required" to fields)))
            }
        })
    }

    fun vdControlSchema():JsonObject=objectSchema("op","package","component","user","display","action","forceStop",
        "filter","outPath","port","maxWidth","quality","x","y","x1","y1","x2","y2","ms","key","text",required=arrayOf("op")).apply {
        val p=getAsJsonObject("properties")
        p.add("user",ToolkitIo.json("type" to "integer","minimum" to 0,"default" to 999,
            "description" to "op=vdmulti：Android 用户 ID"))
        p.add("display",ToolkitIo.json("type" to "integer","minimum" to 0,
            "description" to "op=vdmulti：从 vdstatus 读取的目标显示 ID"))
        p.add("ms",ToolkitIo.json("type" to "integer","description" to "滑动或长按时长，单位毫秒"))
        p.add("forceStop",ToolkitIo.json("type" to "boolean","default" to false,
            "description" to "op=vdmulti：启动前停止明确指定 package 的应用实例"))
        p.add("port",ToolkitIo.json("type" to "integer","minimum" to 1,"maximum" to 65535,"default" to 17801,
            "description" to "外部虚拟屏服务的本机端口，vd2 通常为 17802"))
        p.add("includeFrame",ToolkitIo.json("type" to "boolean","default" to false,
            "description" to "op=vdgrab/vdshot：返回与本次导出对应的帧 ID、显示 ID、来源及缓存状态。"))
        p.add("on",ToolkitIo.json("type" to "boolean","default" to true,"description" to "op=pip：打开或请求关闭窗口。"))
        p.add("fullscreen",ToolkitIo.json("type" to "boolean","default" to false,"description" to "op=pip：新建窗口时以全屏显示；已有PiP窗口保持原模式和尺寸。"))
        for((key,value)in listOf("w" to McpVdPipOptions.DEFAULT_WIDTH,"h" to McpVdPipOptions.DEFAULT_HEIGHT,"dpi" to McpVdPipOptions.DEFAULT_DPI))
            p.add(key,ToolkitIo.json("type" to "integer","minimum" to 1,"maximum" to if(key=="dpi")McpVdPipOptions.MAX_DPI else McpVdPipOptions.MAX_SIDE,
                "default" to value,"description" to "op=pip新建窗口配置；w*h总量不超过${McpVdPipOptions.MAX_PIXELS}像素，实际可用尺寸受设备限制。"))
    }
    fun shellRishSchema(): JsonObject = terminalCommandSchema(includeBackend = false)

    private fun terminalCommandSchema(includeBackend: Boolean): JsonObject {
        val names = if (includeBackend) {
            arrayOf("command", "workingDirectory", "timeoutSeconds", "backend", "autoRoute")
        } else {
            arrayOf("command", "workingDirectory", "timeoutSeconds")
        }
        return objectSchema(*names, required = arrayOf("command")).apply {
            val fields = getAsJsonObject("properties")
            fields.add("env", JsonObject().apply {
                addProperty("type", "object")
                add("additionalProperties", JsonObject().apply { addProperty("type", "string") })
            })
            fields.getAsJsonObject("timeoutSeconds").apply {
                addProperty("minimum", 1)
                addProperty("maximum", 3600)
                addProperty("default", 300)
            }
            if (includeBackend) fields.getAsJsonObject("backend").apply {
                addProperty("description", "app = 应用 UID（默认）；shizuku = 外部 Shizuku；adb = 已激活的内置 ADB（UID 2000），均不回退")
                add("enum", JsonArray().apply { add("app"); add("shizuku"); add("adb") })
                addProperty("default", "app")
            }
            if (includeBackend) fields.getAsJsonObject("autoRoute").apply {
                addProperty("description", "默认 false：用错后端时在输出首行给出「该命令需要 X 后端」提示并保留原输出；" +
                    "true 时仅对只读白名单（logcat -d / pm list / dumpsys 等）自动切换后端，并在首行标注 routedFrom/routedTo")
                addProperty("default", false)
            }
        }
    }
    fun callApiSchema(): JsonObject = objectSchema("engine", "module", "name", "timeoutSeconds",
        required = arrayOf("engine", "name")).apply {
        getAsJsonObject("properties").add("args", JsonObject().apply {
            addProperty("type", "array")
        })
    }

    fun searchApiDocsSchema(): JsonObject = objectSchema("query", "engine", "category", "kind", "offset", "limit").apply {
        val fields = getAsJsonObject("properties")
        fields.getAsJsonObject("query").addProperty("maxLength", 256)
        fields.getAsJsonObject("category").addProperty("maxLength", 128)
        fields.getAsJsonObject("engine").add("enum", JsonArray().apply {
            listOf("all", "rhino", "quickjs", "nodejs", "node", "node24", "rhinojs").forEach { add(it) }
        })
        fields.getAsJsonObject("kind").add("enum", JsonArray().apply { listOf("all", "guide", "legacy").forEach { add(it) } })
        fields.getAsJsonObject("offset").apply { addProperty("minimum", 0); addProperty("maximum", Int.MAX_VALUE); addProperty("default", 0) }
        fields.getAsJsonObject("limit").apply { addProperty("minimum", 1); addProperty("maximum", 20); addProperty("default", 10) }
    }

    fun readApiDocSchema(): JsonObject = objectSchema("id", "indexSha256", "section", "offset", "maxChars", required = arrayOf("id")).apply {
        val fields = getAsJsonObject("properties")
        fields.add("includeExamples", JsonObject().apply { addProperty("type", "boolean"); addProperty("default", true) })
        fields.getAsJsonObject("section").addProperty("maxLength", 80)
        fields.getAsJsonObject("id").addProperty("pattern", "^api-[1-9][0-9]{0,8}$")
        fields.getAsJsonObject("indexSha256").apply { addProperty("maxLength", 71); addProperty("pattern", "^(|sha256:[0-9a-f]{64})$") }
        fields.getAsJsonObject("offset").apply { addProperty("minimum", 0); addProperty("maximum", Int.MAX_VALUE); addProperty("default", 0) }
        fields.getAsJsonObject("maxChars").apply { addProperty("minimum", 128); addProperty("maximum", 32000); addProperty("default", 16000) }
    }

    fun runSchema(): JsonObject = objectSchema(
        "path", "file", "source", "engine", "wait", "timeoutSeconds", "name", "workingDirectory",
        "includeLogs", "afterLogId", "logLimit", "maxLogChars"
    ).apply {
        getAsJsonObject("properties").getAsJsonObject("timeoutSeconds").apply {
            addProperty("minimum", McpRunInput.WAIT_TIMEOUT_MIN_SECONDS)
            addProperty("maximum", McpRunInput.WAIT_TIMEOUT_MAX_SECONDS)
            addProperty("default", 60)
            addProperty("description", McpRunInput.WAIT_TIMEOUT_DESCRIPTION)
        }
        getAsJsonObject("properties").apply {
            getAsJsonObject("path").addProperty("description", "相对操作目录的现有 .js 文件路径；仅支持 .js（.mjs/.auto/.xml 目前只能从手机运行）")
            getAsJsonObject("file").addProperty("description", "path 的别名；同样仅支持 .js 文件")
        }
        add("oneOf", JsonArray().apply {
            listOf("path", "file", "source").forEach { key ->
                add(JsonObject().apply { add("required", JsonArray().apply { add(key) }) })
            }
        })
        getAsJsonObject("properties").add("config", JsonObject().apply {
            addProperty("type", "object")
            add("properties", JsonObject().apply {
                add("path", JsonObject().apply {
                    add("oneOf", JsonArray().apply {
                        add(JsonObject().apply { addProperty("type", "string") })
                        add(JsonObject().apply {
                            addProperty("type", "array")
                            add("items", JsonObject().apply { addProperty("type", "string") })
                        })
                    })
                })
                listOf("workingDirectory", "engine").forEach {
                    add(it, JsonObject().apply { addProperty("type", "string") })
                }
                listOf("delay", "interval", "loopTimes").forEach {
                    add(it, JsonObject().apply { addProperty("type", "integer"); addProperty("minimum", 0) })
                }
                add("arguments", JsonObject().apply { addProperty("type", "object") })
            })
            addProperty("additionalProperties", false)
        })
    }

    fun uiFindSchema(): JsonObject = uiSelectorSchema("text", "resourceId", "contentDesc", "className", "bounds",
        "x", "y", "limit", "timeoutMillis", "exact")
    fun uiClickSchema(): JsonObject = uiSelectorSchema("text", "resourceId", "contentDesc", "className", "bounds",
        "x", "y", "index", "timeoutMillis", "exact")
    fun uiLongClickSchema(): JsonObject = uiSelectorSchema("text", "resourceId", "contentDesc", "className", "bounds",
        "x", "y", "index", "timeoutMillis", "exact")
    fun uiInputSchema(): JsonObject = uiSelectorSchema("text", "resourceId", "contentDesc", "className", "bounds",
        "index", "timeoutMillis", "exact", required = arrayOf("text"))
    fun uiNodeActionSchema(): JsonObject = uiSelectorSchema("text", "resourceId", "contentDesc", "className",
        "bounds", "index", "timeoutMillis", "exact", "action", "args", required = arrayOf("action")).apply {
        getAsJsonObject("properties").add("args", JsonObject().apply { addProperty("type", "object") })
    }
    fun uiSwipeSchema(): JsonObject = objectSchema("x1", "y1", "x2", "y2", "durationMillis",
        required = arrayOf("x1", "y1", "x2", "y2"))
    fun uiGlobalSchema(): JsonObject = objectSchema("action", required = arrayOf("action"))
    fun uiWaitSchema(): JsonObject = uiSelectorSchema("index", "text", "resourceId", "contentDesc", "className", "bounds",
        "timeoutMillis", "intervalMillis", "exact")
    fun uiScrollSchema(): JsonObject = uiSelectorSchema("direction", "text", "resourceId", "contentDesc",
        "className", "timeoutMillis", "exact", supportsWindow = false)
    fun appListSchema(): JsonObject = objectSchema("query", "includeSystem", "limit")
    fun appInfoSchema(): JsonObject = objectSchema("packageName", required = arrayOf("packageName"))
    fun appLaunchSchema(): JsonObject = objectSchema("packageName", "activity",
        required = arrayOf("packageName"))
    fun appFreeformSchema(): JsonObject = objectSchema(
        "packageName", "activity", "bounds", "boundsUnit", "preset", "animation",
        required = arrayOf("packageName"),
    ).apply {
        val properties = getAsJsonObject("properties")
        properties.getAsJsonObject("activity").addProperty("description", "可选。同包的 .MainActivity、完整类名或扁平组件名。")
        properties.add("bounds", ToolkitIo.json(
            "type" to "array", "minItems" to 4, "maxItems" to 4,
            "items" to ToolkitIo.json("type" to "number"),
            "description" to "按 [left, top, right, bottom] 指定边界。ratio 取 0 到 1，px 使用主显示器内的整数像素。",
        ))
        properties.add("boundsUnit", ToolkitIo.json("type" to "string", "enum" to McpFreeformRequest.unitNames,
            "default" to "ratio", "description" to "使用 px 时必须提供 bounds。"))
        properties.add("preset", ToolkitIo.json("type" to "string", "enum" to McpFreeformRequest.presetNames,
            "description" to "与 bounds 互斥。两者都不传时使用 portrait。"))
        properties.add("animation", ToolkitIo.json("type" to "string", "enum" to McpFreeformRequest.animationNames,
            "default" to "system", "description" to "动画请求由系统决定是否采用。"))
        add("allOf", JsonArray().apply {
            add(ToolkitIo.json("not" to ToolkitIo.json("required" to listOf("bounds", "preset"))))
            add(ToolkitIo.json(
                "if" to ToolkitIo.json("required" to listOf("boundsUnit"),
                    "properties" to ToolkitIo.json("boundsUnit" to ToolkitIo.json("const" to "px"))),
                "then" to ToolkitIo.json("required" to listOf("bounds"), "properties" to ToolkitIo.json(
                    "bounds" to ToolkitIo.json("items" to ToolkitIo.json("type" to "integer", "minimum" to 0)))),
                "else" to ToolkitIo.json("properties" to ToolkitIo.json(
                    "bounds" to ToolkitIo.json("items" to ToolkitIo.json("minimum" to 0, "maximum" to 1)))),
            ))
        })
    }
    fun appSettingsSchema(): JsonObject = objectSchema("packageName")
    fun appUrlSchema(): JsonObject = objectSchema("url", required = arrayOf("url"))
    fun apkInstallSchema(): JsonObject = objectSchema("path", required = arrayOf("path"))
    fun apkUninstallSchema(): JsonObject = objectSchema("packageName", required = arrayOf("packageName"))
    private fun uiWindowSchema(vararg names: String, required: Array<String> = emptyArray()): JsonObject =
        objectSchema(*names, "windowId", "displayId", "packageName", required = required).apply {
            val fields = getAsJsonObject("properties")
            fields.add("windowId", ToolkitIo.json("type" to "integer", "minimum" to 0, "maximum" to Int.MAX_VALUE,
                "description" to "get_ui_layout 的 windows[].id。指定后只读取或执行该窗口的节点动作。"))
            fields.add("displayId", ToolkitIo.json("type" to "integer", "minimum" to 0, "maximum" to Int.MAX_VALUE,
                "description" to "可选，用 windows[].displayId 校验目标所在显示屏。必须同时提供 windowId。"))
            fields.add("packageName", ToolkitIo.json("type" to "string", "minLength" to 1, "maxLength" to 255,
                "description" to "可选，精确校验目标窗口的包名。必须同时提供 windowId。"))
        }

    private fun uiSelectorSchema(vararg names: String, required: Array<String> = emptyArray(),
                                 supportsWindow: Boolean = true): JsonObject =
        (if (supportsWindow) uiWindowSchema(*names, required = required) else objectSchema(*names, required = required)).apply {
            val properties = getAsJsonObject("properties")
            val nested = objectSchema("text", "resourceId", "contentDesc", "contentDescription", "className", "bounds", "x", "y", "index", "exact")
            val bounds = JsonObject().apply {
                add("oneOf", JsonArray().apply {
                    add(JsonObject().apply { addProperty("type", "string") })
                    add(JsonObject().apply {
                        addProperty("type", "array"); addProperty("minItems", 4); addProperty("maxItems", 4)
                        add("items", JsonObject().apply { addProperty("type", "integer") })
                    })
                    add(JsonObject().apply { addProperty("type", "object") })
                })
            }
            nested.getAsJsonObject("properties").add("bounds", bounds.deepCopy())
            properties.add("selector", nested)
            if (properties.has("bounds")) properties.add("bounds", bounds)
        }

    fun objectSchema(vararg names: String, required: Array<String> = emptyArray()) = JsonObject().apply {
        addProperty("type", "object")
        add("properties", JsonObject().apply {
            names.forEach { name ->
                add(name, JsonObject().apply {
                    if (name in numberArrayParams) {
                        // 坐标点/矩形：[x,y] 或 [l,t,r,b]
                        addProperty("type", "array")
                        add("items", JsonObject().apply { addProperty("type", "number") })
                        addProperty("minItems", 2); addProperty("maxItems", 4)
                    } else {
                        addProperty("type", when (name) {
                            in integerParams -> "integer"
                            in booleanParams -> "boolean"
                            else -> "string"
                        })
                    }
                })
            }
        })
        if (required.isNotEmpty()) add("required", JsonArray().apply { required.forEach { add(it) } })
        addProperty("additionalProperties", false)
    }
}
