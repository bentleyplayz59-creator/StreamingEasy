package com.bentleyplayz.streambridge

import android.content.Context

/**
 * Compatibility placeholder for the earlier WebRTC prototype.
 *
 * The current Twitch pipeline uses RootEncoder's RTMP implementation directly;
 * no WebRTC PeerConnection is created or needed for Twitch ingest.
 */
@Deprecated("The active streaming pipeline uses RTMP directly.")
class WebRtcMediaEngine(@Suppress("UNUSED_PARAMETER") context: Context) {
    fun dispose() = Unit
}
