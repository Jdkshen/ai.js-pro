package com.jdkshen.aijspro.mcp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object McpWorkspaceReview {
    @JvmStatic fun call(context: Context, args: JSONObject): JSONObject {
        val store = McpService.workspaceStore(context)
        val action = args.getString("action")
        if (action == "list") return JSONObject().put("items",JSONArray().apply {
            store.list().forEach { put(describe(it)) }
        })
        val id = args.getString("workspaceId")
        if (action == "diff") return JSONObject(store.diffPage(id,
            args.optString("expectedStagedRevision").ifEmpty { null },
            args.optString("cursor").ifEmpty { null },true).toString())
        return describe(store.review(id,args.getString("expectedStagedRevision"),action))
    }
    private fun describe(ws: McpWorkspaceStore.Workspace) = JSONObject()
        .put("workspaceId",ws.id).put("targetPath",ws.targetPath)
        .put("state",ws.state).put("pendingApproval",ws.pendingApproval)
        .put("updatedAt",ws.updatedAt).put("createdAt",ws.createdAt)
        .put("changedFiles",ws.changedFiles).put("changedPaths",JSONArray(ws.changedPaths))
        .put("stagedRevision",ws.stagedRevision).put("hasBackup",ws.hasBackup)
        .put("discarded",ws.discarded).put("recoveryFailed",JSONArray(ws.recoveryFailed))
}
