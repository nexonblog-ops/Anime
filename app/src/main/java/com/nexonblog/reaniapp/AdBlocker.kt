package com.nexonblog.reaniapp

import android.net.Uri
import android.webkit.WebResourceRequest
import java.util.Locale

class AdBlocker {

    private val blockedHosts = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "taboola.com",
        "outbrain.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "juicyads.com",
        "exoclick.com",
        "trafficjunky.com",
        "hilltopads.com",
        "adsterra.com",
        "revcontent.com",
        "mgid.com",
        "criteo.com",
        "scorecardresearch.com",
        "histats.com",
        "statcounter.com"
    )

    private val adPathKeywords = listOf(
        "/ads",
        "/adserver",
        "/banner",
        "/popunder",
        "/popup",
        "doubleclick",
        "googlesyndication"
    )

    private val allowHosts = setOf(
        "reanime.cz",
        "anissia.net",
        "generativelanguage.googleapis.com"
    )

    fun isBlockedRequest(request: WebResourceRequest): Boolean {
        val uri = request.url ?: return false
        return isBlockedUrl(uri.toString())
    }

    fun isBlockedUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return false
        val fullUrl = url.lowercase(Locale.ROOT)

        if (allowHosts.any { host == it || host.endsWith(".$it") }) {
            return false
        }

        if (blockedHosts.any { host == it || host.endsWith(".$it") }) {
            return true
        }

        val isMediaOrSubtitle = fullUrl.contains(".m3u8") ||
            fullUrl.contains(".mp4") ||
            fullUrl.contains(".mpd") ||
            fullUrl.contains(".ts") ||
            fullUrl.contains(".ass") ||
            fullUrl.contains(".srt") ||
            fullUrl.contains(".smi") ||
            fullUrl.contains(".zip")

        if (isMediaOrSubtitle) {
            return false
        }

        return adPathKeywords.any { fullUrl.contains(it) }
    }

    fun isPopupRedirect(targetUrl: String?, currentUrl: String?): Boolean {
        if (targetUrl.isNullOrBlank()) return true
        if (isBlockedUrl(targetUrl)) return true

        val targetHost = runCatching { Uri.parse(targetUrl).host?.lowercase(Locale.ROOT) }
            .getOrNull()
            .orEmpty()
            .removePrefix("www.")
        val currentHost = runCatching { Uri.parse(currentUrl ?: "").host?.lowercase(Locale.ROOT) }
            .getOrNull()
            .orEmpty()
            .removePrefix("www.")

        if (targetHost.contains("anissia.net")) return false
        if (currentHost.isBlank() || targetHost.isBlank()) return false

        // 영상 재생기나 CDN 도메인은 막지 않고, 명확한 광고/팝업 도메인만 차단
        return blockedHosts.any { targetHost == it || targetHost.endsWith(".$it") }
    }
}
