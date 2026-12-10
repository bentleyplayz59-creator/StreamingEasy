package com.bentleyplayz.streambridge

object StreamState {
    @Volatile var microphoneMuted: Boolean = false
    @Volatile var isStreaming: Boolean = false
    @Volatile var isConnecting: Boolean = false
    @Volatile var isBreakScreenActive: Boolean = false
}
