package dev.adbgateway.rpc

enum class RpcSurface(val wireName: String) {
    MCP("mcp"),
    REST_API("api");

    companion object {
        fun fromWire(raw: String?): RpcSurface =
            if (raw.equals("api", ignoreCase = true) || raw.equals("rest_api", ignoreCase = true)) {
                REST_API
            } else {
                MCP
            }
    }
}
