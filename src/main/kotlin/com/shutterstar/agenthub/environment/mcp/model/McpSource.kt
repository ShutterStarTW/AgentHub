package com.shutterstar.agenthub.environment.mcp.model

data class McpSource(
    val agentId: String,
    val configPath: String,
    val sourceName: String,
    val projectName: String? = null,
    /** The config keeps the server but switches it off (`disabled: true` / `enabled: false`). */
    val disabled: Boolean = false,
)
