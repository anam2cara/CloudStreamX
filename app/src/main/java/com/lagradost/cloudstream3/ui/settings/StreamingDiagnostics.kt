package com.lagradost.cloudstream3.ui.settings

import android.net.Uri

/**
 * Keeps logcat entries useful for diagnosing CloudStream providers, extractors, network requests,
 * streaming and media playback. Sanitization is applied before the log can be copied or saved.
 */
internal object StreamingDiagnostics {
    private val logLine = Regex(
        """^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+\\d+\\s+\\d+\\s+([VDIWEF])\\s+([^:]+?)\\s*:\\s?(.*)$"""
    )

    private val ignoredTags = Regex(
        """(?i)^(?:VRI.*|BufferQueueProducer|BLASTBufferQueue|InsetsController|SurfaceView|DisplayCutout|ImeTracker|ActivityTaskManager|WindowManager|Choreographer|ViewRootImpl.*|RealImageLoader|InputMethodManager.*|DecorView|OpenGLRenderer|AdrenoVK.*|SurfaceFlinger|InputDispatcher)$"""
    )

    private val diagnosticTags = Regex(
        """(?i)^(?:PLG|PluginManager|PluginInstance|MainAPI|RepoLink|ApiError|NiceHttp|HubCloud|BuzzServer|MediaHTTPConnection|DefaultHttpDataSource|HttpDataSource|OkHttp.*|Cronet.*|ExoPlayerImpl.*|MediaCodec.*|AudioTrack|VideoFrameReleaseHelper|EventLogger|HlsPlaylistTracker|HlsMediaSource|DashMediaSource|ManifestParser|Torrent|Vids)$"""
    )

    private val playerTags = Regex(
        """(?i)^(?:CS3ExoPlayer|ExoPlayerImpl.*|MediaCodec.*|AudioTrack|MediaHTTPConnection|DefaultHttpDataSource|HttpDataSource.*|OkHttp.*|Cronet.*|VideoFrameReleaseHelper|EventLogger)$"""
    )

    private val providerTag = Regex("""(?i)^.*(?:Provider|Extractor|Server|MainAPI|ApiError)$""")

    private val diagnosticMessage = Regex(
        """(?i)(?:STREAM_DIAG|failed to find stream link|failed to extract|failed to load plugin|loaded plugin|loading plugin|unloading plugin|RepositoryData|safeApiCall|ExtractorLink|UnknownHostException|NXDOMAIN|UnknownServiceException|SocketTimeoutException|ConnectException|ConnectTimeoutException|InterruptedIOException|SocketException|Connection reset|Broken pipe|SSLHandshakeException|SSLException|CertPathValidatorException|TLS handshake|HTTP(?:/\\d(?:\\.\\d)?)?\\s*(?:response|status)?\\s*[1-5]\\d\\d|response code\\s*=\\s*[1-5]\\d\\d|status(?:Code| code)?\\s*[=: ]\\s*[1-5]\\d\\d|InvalidResponseCodeException|content-type|content-length|mime.?type|codec|resolution|video.?size|bitrate|frame.?rate|\\bfps\\b|sample.?rate|buffering|playback.?exception|PlaybackException|LoadError|HttpDataSourceException|ParserException|DecoderInitializationException|MediaCodec.*Exception|renderer.*error|unsupported.*format|failed to connect|connect(?:ion)? timeout|read timeout|seek (?:failed|request|error)|not seekable|Rendered first frame|playback_state|playback_error|video_size|first_frame|tracks=|selected.*track|manifest|\\bHLS\\b|\\bDASH\\b|m3u8|\\.mpd|\\.m3u8|magnet:|torrent|redirect|provider.*(?:error|failed)|extractor.*(?:error|failed))"""
    )

    private val sensitiveHeaderLine = Regex(
        """(?i)((?:^|[\\s,])(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key)\\s*:\\s*)[^\\r\\n]*"""
    )

    private val sensitiveAssignment = Regex(
        """(?i)\\b(authorization|proxy-authorization|cookie|set-cookie|x-api-key|api[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|password|passwd|passphrase|token|signature|sig|jwt)\\s*[:=]\\s*("[^"]*"|'[^']*'|[^,\\s;&]+)"""
    )

    private val urlPattern = Regex("""(?i)\\bhttps?://[^\\s"'<>]+""")
    private val urlUserInfo = Regex("""(?i)(https?://)[^/\\s@]+@""")

    fun filter(lines: Sequence<String>): List<String> {
        val filtered = lines
            .map(::sanitize)
            .filter(::isRelevant)
            .toList()

        return filtered.ifEmpty {
            listOf("No provider/server/streaming diagnostics found for the current app process.")
        }
    }

    private fun isRelevant(line: String): Boolean {
        val match = logLine.matchEntire(line) ?: return diagnosticMessage.containsMatchIn(line)

        val level = match.groupValues[1]
        val tag = match.groupValues[2].trim()
        val message = match.groupValues[3]

        if (ignoredTags.matches(tag)) return false
        if (diagnosticTags.matches(tag) || providerTag.matches(tag)) return true

        // Keep errors/warnings from the player and media/network stack even when the message text
        // does not contain a standard exception name.
        if (playerTags.matches(tag) && (level == "E" || level == "W" || level == "F")) return true

        return diagnosticMessage.containsMatchIn(message)
    }

    private fun sanitize(line: String): String {
        var result = line.replace(urlUserInfo) { match ->
            "${match.groupValues[1]}<redacted>@"
        }

        // A URL host/path is useful for diagnosing dead domains; query strings and fragments often
        // contain signed playback tokens, so omit them from the copy/save output.
        result = result.replace(urlPattern) { match ->
            val rawUrl = match.value
            val trailing = rawUrl.takeLastWhile { it in ".,;:!)]}" }
            val candidate = rawUrl.dropLast(trailing.length)
            val safeUrl = runCatching {
                Uri.parse(candidate).buildUpon().clearQuery().fragment(null).build().toString()
            }.getOrElse {
                candidate.substringBefore('?').substringBefore('#')
            }
            safeUrl + trailing
        }

        result = result.replace(sensitiveHeaderLine) { match ->
            "${match.groupValues[1]}<redacted>"
        }
        result = result.replace(sensitiveAssignment) { match ->
            "${match.groupValues[1]}=<redacted>"
        }
        return result
    }
}
