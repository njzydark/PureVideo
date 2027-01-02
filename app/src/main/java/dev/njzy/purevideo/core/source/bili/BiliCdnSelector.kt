package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.*
import java.net.URI
import java.util.Locale
import org.json.JSONObject

private val IPV4_HOST_REGEX = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
private val XY_MCDN_REGEX = Regex("""^xy\d+\.mcdn\.""")
private val XY_PCDN_QUAD_REGEX = Regex("""^xy\d+x\d+x\d+x\d+xy\.""")
private val DOMESTIC_REWRITABLE_UPOS_HOST_REGEX =
    Regex("""^upos-[a-z0-9]+-(?!302)[a-z0-9]+\.bilivideo\.com$""")

private val CROSS_VENDOR_UPOS_FALLBACK_HOSTS =
    listOf(
        "upos-sz-mirrorali.bilivideo.com",
        "upos-sz-mirrorcoso1.bilivideo.com",
        "upos-sz-mirrorhwb.bilivideo.com",
    )

private val TIER1_UPOS_PREFIXES =
    listOf(
        "upos-sz-mirrorcos",
        // Only direct-206 mirrorhwb stays Tier 1; bare mirrorhw and mirrorhwo1 302-redirect to slow yirujs.com PCDN.
        "upos-sz-mirrorhwb",
        "upos-sz-mirrorali",
        "upos-sz-mirror08c",
        "upos-sz-estgcos",
        "upos-sz-estghw",
        "upos-sz-estgoss",
        "upos-hz-mirror",
    )

private val TIER4_OVERSEAS_TOKENS =
    listOf(
        "akamaized.net",
        "mirroraliov",
        "mirrorcosov",
        "mirrorhwov",
        "bilivideo.net",
    )

private val TIER5_PCDN_TOKENS =
    listOf(
        "mcdn.bilivideo",
        "edge.mountaintoys.cn",
        "mountaintoys.cn",
        "yirujs.com",
        "szbdyd.com",
        "pcdn",
        "bcache",
    )

/**
 * Extracts host in lowercase from an HTTP(S) URL without Android dependencies.
 */
fun extractUrlHost(rawUrl: String): String {
    val clean = rawUrl.trim()
    if (clean.isEmpty()) return ""
    val fromUri = runCatching { URI(clean).host }.getOrNull()
    if (!fromUri.isNullOrBlank()) return fromUri.lowercase(Locale.US)
    val afterScheme = clean.substringAfter("://", "")
    if (afterScheme.isEmpty()) return ""
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    return if (hostPort.startsWith("[")) {
        hostPort.substringBefore(']') + "]"
    } else {
        hostPort.substringBefore(':')
    }.lowercase(Locale.US)
}

/**
 * Scores Bilibili CDN URLs by real-world stability for 4K/8K streaming:
 * - Tier 1 (+100): Domestic official UPOS mirrors (COS / HW-b / Ali / 08c / ESTG / HZ)
 * - Tier 2 (+70): Other domestic UPOS mirrors (e.g. mirrorbd, bare mirrorhw and mirrorhwo1 which may 302 to yirujs PCDN)
 * - Tier 3 (+40): Standard *.bilivideo.com / *.bilivideo.cn
 * - Tier 4 (+10): Overseas / Akamai nodes (high packet loss or strict 403 in CN; keep as fallback)
 * - Tier 5 (-100): Home-broadband PCDN / edge nodes (mcdn / mountaintoys.cn / yirujs.com / szbdyd / pcdn / bcache / xy*x*x*x*xy.* / raw IP literal)
 */
fun scoreCdnUrl(rawUrl: String): Int {
    val host = extractUrlHost(rawUrl)
    if (host.isEmpty()) return -1000
    val bareHost = host.removePrefix("[").removeSuffix("]")

    val isLiteralIp = IPV4_HOST_REGEX.matches(bareHost) || ':' in bareHost
    if (
        isLiteralIp ||
            XY_MCDN_REGEX.containsMatchIn(bareHost) ||
            XY_PCDN_QUAD_REGEX.containsMatchIn(bareHost) ||
            TIER5_PCDN_TOKENS.any { it in bareHost }
    ) {
        return -100
    }
    if (TIER4_OVERSEAS_TOKENS.any { it in bareHost }) {
        return 10
    }
    if (TIER1_UPOS_PREFIXES.any { bareHost.startsWith(it) || it in bareHost }) {
        return 100
    }
    if ("upos-" in bareHost) {
        return 70
    }
    if (bareHost.endsWith(".bilivideo.com") || bareHost.endsWith(".bilivideo.cn")) {
        return 40
    }
    return 0
}

/**
 * Deduplicates and ranks `baseUrl` + all `backupUrls` from best to worst CDN tier.
 * Strictly stable within the same tier so Bilibili's server-provided `baseUrl` stays first
 * when all candidates belong to the same tier (e.g. all Tier 5 MCDN/PCDN with no `upos-*`).
 * Never drops Tier 4/5 nodes — keeps them at the tail as last-resort failover targets.
 */
fun rankCdnUrls(baseUrl: String, backupUrls: List<String> = emptyList()): List<String> {
    val deduped = LinkedHashSet<String>()
    baseUrl.trim().takeIf { it.isNotEmpty() }?.let { deduped += it }
    for (u in backupUrls) {
        u.trim().takeIf { it.isNotEmpty() }?.let { deduped += it }
    }
    if (deduped.size <= 1) return deduped.toList()
    return deduped
        .withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<String>> { scoreCdnUrl(it.value) }
                .thenBy { it.index }
        )
        .map { it.value }
}

private fun hasDisallowedOsQueryParam(query: String): Boolean {
    if (query.isEmpty()) return false
    for (pair in query.split('&')) {
        val eq = pair.indexOf('=')
        if (eq <= 0) continue
        if (pair.substring(0, eq).equals("os", ignoreCase = true)) {
            val value = pair.substring(eq + 1).trim().lowercase(Locale.US)
            if (value == "mcdn" || value == "bcache") return true
        }
    }
    return false
}

private fun isRewritableDomesticUposUrl(rawUrl: String): Boolean {
    val clean = rawUrl.trim()
    val host = extractUrlHost(clean)
    if (!DOMESTIC_REWRITABLE_UPOS_HOST_REGEX.matches(host)) return false
    if (scoreCdnUrl(clean) <= 10) return false
    val schemeIdx = clean.indexOf("://")
    if (schemeIdx <= 0) return false
    val afterScheme = clean.substring(schemeIdx + 3)
    val pathStart = afterScheme.indexOf('/')
    if (pathStart < 0) return false
    val pathAndQuery = afterScheme.substring(pathStart).substringBefore('#')
    val queryIdx = pathAndQuery.indexOf('?')
    val path = if (queryIdx >= 0) pathAndQuery.substring(0, queryIdx) else pathAndQuery
    if ("/upgcxcode/" !in path) return false
    val query = if (queryIdx >= 0) pathAndQuery.substring(queryIdx + 1) else ""
    return !hasDisallowedOsQueryParam(query)
}

private fun rewriteUposUrlHostToHttps(templateUrl: String, targetHost: String): String? {
    val clean = templateUrl.trim()
    val schemeIdx = clean.indexOf("://")
    if (schemeIdx <= 0) return null
    val afterScheme = clean.substring(schemeIdx + 3)
    val pathStart = afterScheme.indexOf('/')
    if (pathStart < 0) return null
    return "https://$targetHost${afterScheme.substring(pathStart)}"
}

private enum class UposVendor { ALI, COS, HW, OTHER }

private fun classifyUposVendor(rawUrl: String): UposVendor {
    val host = extractUrlHost(rawUrl)
    return when {
        "mirrorali" in host || "estgoss" in host -> UposVendor.ALI
        "mirrorcos" in host || "estgcos" in host || "tf-all-tx" in host -> UposVendor.COS
        "mirrorhw" in host || "estghw" in host || "mirror08" in host || "tf-all-hw" in host -> UposVendor.HW
        else -> UposVendor.OTHER
    }
}

private fun interleaveByVendor(tier1Urls: List<String>): List<String> {
    if (tier1Urls.size <= 1) return tier1Urls
    val queues = LinkedHashMap<UposVendor, ArrayDeque<String>>()
    for (url in tier1Urls) {
        queues.getOrPut(classifyUposVendor(url)) { ArrayDeque() }.addLast(url)
    }
    if (queues.size <= 1) return tier1Urls
    val result = ArrayList<String>(tier1Urls.size)
    while (true) {
        var progressed = false
        for (queue in queues.values) {
            if (queue.isNotEmpty()) {
                result += queue.removeFirst()
                progressed = true
            }
        }
        if (!progressed) break
    }
    return result
}

/**
 * Expands a ranked Bilibili stream URL list with compact cross-vendor domestic Tier-1 UPOS mirrors
 * whenever a safe signed domestic `/upgcxcode/` UPOS template (`os != mcdn/bcache`, non-302,
 * non-overseas) is present.
 *
 * Ordering (strictly prioritizes Bilibili's real signed URLs to avoid cross-vendor `upsig` 403s):
 * 1. All server-returned official URLs (`score >= 40`: Tier 1 interleaved by vendor when multiple
 *    Tier-1 vendors exist, then Tier 2, then Tier 3) — `#0` is ALWAYS a genuine server-signed URL;
 * 2. Up to 3 synthesized cross-vendor domestic UPOS mirrors (`ALI` / `COS` / `HW`), rotated so
 *    vendors distinct from `#0` come first for fast failover out of a congested cloud vendor;
 * 3. Remaining original Tier-4 overseas and Tier-5 PCDN/MCDN URLs preserved at the tail.
 */
fun expandDomesticUposMirrors(rankedUrls: List<String>): List<String> {
    if (rankedUrls.isEmpty()) return rankedUrls
    val templateUrl = rankedUrls.firstOrNull { isRewritableDomesticUposUrl(it) } ?: return rankedUrls

    val existingHosts =
        rankedUrls.mapNotNullTo(HashSet()) { url ->
            extractUrlHost(url).takeIf { it.isNotEmpty() }
        }
    val primaryVendor = classifyUposVendor(rankedUrls.first())
    val orderedFallbackHosts =
        CROSS_VENDOR_UPOS_FALLBACK_HOSTS.sortedBy { host ->
            if (classifyUposVendor("https://$host/") == primaryVendor) 1 else 0
        }
    val synthesized =
        orderedFallbackHosts.mapNotNull { fallbackHost ->
            if (fallbackHost in existingHosts) null
            else rewriteUposUrlHostToHttps(templateUrl, fallbackHost)
        }

    val originalTier1 = rankedUrls.filter { scoreCdnUrl(it) == 100 }
    val originalOfficialMid = rankedUrls.filter { scoreCdnUrl(it) in 40..99 }
    val originalTail = rankedUrls.filter { scoreCdnUrl(it) < 40 }

    val merged = LinkedHashSet<String>(rankedUrls.size + synthesized.size)
    merged += interleaveByVendor(originalTier1)
    merged += originalOfficialMid
    merged += synthesized
    merged += originalTail
    return merged.toList()
}

/**
 * Extracts all ranked candidate URLs from a Bilibili DASH / durl JSON object,
 * augmented with cross-vendor domestic UPOS mirrors when safely rewritable.
 */
fun extractRankedStreamUrls(obj: JSONObject): List<String> {
    val base =
        obj.optString("baseUrl")
            .ifBlank { obj.optString("base_url") }
            .ifBlank { obj.optString("url") }
    val backups = mutableListOf<String>()
    val arr = obj.optJSONArray("backupUrl") ?: obj.optJSONArray("backup_url")
    if (arr != null) {
        for (i in 0 until arr.length()) {
            val u = arr.optString(i).trim()
            if (u.isNotEmpty()) backups += u
        }
    } else {
        val singleBackup =
            obj.optString("backupUrl").ifBlank { obj.optString("backup_url") }.trim()
        if (singleBackup.isNotEmpty()) backups += singleBackup
    }
    return expandDomesticUposMirrors(rankCdnUrls(base, backups))
}

/**
 * Bilibili DASH codec priority calibrated for Media3 1.5.x + B3110 XR2+ Gen 2:
 * - Bilibili's SDR HEVC (`hev1`) streams frequently omit VPS `layerInfos`, which triggers
 *   upstream Media3 `HevcConfig.parseImpl:162` `IndexOutOfBoundsException: index (0) must be less than size (0)`.
 * - Therefore SDR tiers (`qn != 125 && qn != 126`) prioritize hardware-accelerated AVC (3) > AV1 (2) > HEVC (1),
 *   while HDR10 (`125`) & Dolby Vision (`126`) prioritize DV/HEVC (4) with automatic fallback if parsing fails.
 */
fun biliCodecPriority(codecs: String, codecId: Int, qn: Int = 0): Int {
    val c = codecs.lowercase(Locale.US)
    val isHdrOrDvTier = qn == 125 || qn == 126 || c.startsWith("dvh") || c.startsWith("dvhe")
    if (isHdrOrDvTier) {
        return when {
            c.startsWith("dvh") ||
                c.startsWith("dvhe") ||
                c.startsWith("hvc1") ||
                c.startsWith("hev1") ||
                codecId == 12 -> 4
            c.startsWith("avc") || codecId == 7 -> 2
            c.startsWith("av01") || codecId == 13 -> 1
            else -> 0
        }
    }
    return when {
        c.startsWith("avc") || codecId == 7 -> 3
        c.startsWith("av01") || codecId == 13 -> 2
        c.startsWith("hvc1") || c.startsWith("hev1") || codecId == 12 -> 1
        else -> 0
    }
}

fun biliCodecLabel(codecs: String, codecId: Int): String {
    val c = codecs.lowercase(Locale.US)
    return when {
        c.startsWith("dvh") || c.startsWith("dvhe") -> "Dolby Vision"
        c.startsWith("hvc1") || c.startsWith("hev1") || codecId == 12 -> "HEVC"
        c.startsWith("avc") || codecId == 7 -> "AVC"
        c.startsWith("av01") || codecId == 13 -> "AV1"
        else -> codecs.substringBefore('.').uppercase(Locale.US).ifBlank { "VIDEO" }
    }
}

data class DecodeFallbackResult(
    val target: PlaybackTarget,
    val toastMessage: String,
    val triedVideoUrl: String? = null,
    val triedAudioId: Int? = null,
)

/**
 * Media3 error codes indicating codec / container / audio-sink incompatibility rather than
 * transient network drops (where blindly retrying the identical stream 3 times would always fail).
 */
fun isDecoderOrFormatPlaybackError(errorCode: Int): Boolean =
    errorCode in
        setOf(
            4001, // ERROR_CODE_DECODER_INIT_FAILED
            4002, // ERROR_CODE_DECODER_QUERY_FAILED
            4003, // ERROR_CODE_DECODING_FAILED
            4004, // ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
            4005, // ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
            5001, // ERROR_CODE_AUDIO_TRACK_INIT_FAILED
            5002, // ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
            3001, // ERROR_CODE_PARSING_CONTAINER_MALFORMED
            3003, // ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        )

fun isAudioDecodePlaybackError(errorCode: Int): Boolean =
    errorCode in setOf(5001, 5002)

/**
 * Also treats `UnexpectedLoaderException` wrapping `IndexOutOfBoundsException` / `ParserException`
 * (e.g. Media3 `HevcConfig.parseImpl:162` on Bilibili non-standard `hev1` boxes) as an immediate
 * codec/format fallback trigger instead of blindly retrying the exact same broken stream 3 times.
 */
fun isContainerOrDecodeFallbackError(errorCode: Int, cause: Throwable?): Boolean {
    if (isDecoderOrFormatPlaybackError(errorCode)) return true
    var cur = cause
    var depth = 0
    while (cur != null && depth < 6) {
        if (cur is IndexOutOfBoundsException || cur.javaClass.simpleName == "ParserException") {
            return true
        }
        cur = cur.cause
        depth++
    }
    return false
}

private val SPECIAL_AUDIO_IDS = setOf(30251, 30250) // Hi-Res FLAC, Dolby Atmos E-AC-3
private val SAFE_AAC_AUDIO_PRIORITY = listOf(30280, 30232, 30216)

/**
 * Pure JVM codec / audio / quality degradation state machine on decoder failure:
 * 1. If audio failure and current track is FLAC (30251) or Dolby (30250) -> fall back to AAC (30280 -> 30232 -> 30216).
 * 2. Within current quality tier (`selectedVideoQn`), try next untested `fallbackVariant` (e.g. AV1 -> HEVC -> AVC).
 * 3. If audio is still FLAC / Dolby and hasn't been tried yet -> fall back to AAC (30280).
 * 4. Step down one quality tier (`qn < selectedVideoQn`) to next untested `BiliVideoOption`.
 */
fun selectNextDecodeFallback(
    current: PlaybackTarget,
    triedVideoUrls: Set<String>,
    triedAudioIds: Set<Int>,
    isAudioError: Boolean = false,
): DecodeFallbackResult? {
    val activeVideo = current.activeVideoOption
    val activeAudio = current.activeAudioOption

    fun findSafeAacAudio(): BiliAudioOption? {
        if (activeAudio == null || activeAudio.id !in SPECIAL_AUDIO_IDS) return null
        for (aacId in SAFE_AAC_AUDIO_PRIORITY) {
            val candidate = current.audioOptions.firstOrNull { it.id == aacId }
            if (candidate != null && candidate.id !in triedAudioIds && candidate.id != activeAudio.id) {
                return candidate
            }
        }
        return current.audioOptions.firstOrNull {
            it.id !in SPECIAL_AUDIO_IDS && it.id !in triedAudioIds && it.id != activeAudio.id
        }
    }

    // Step 1: Explicit audio failure on FLAC/Dolby -> downgrade audio to AAC first
    if (isAudioError) {
        val safeAudio = findSafeAacAudio()
        if (safeAudio != null) {
            return DecodeFallbackResult(
                target = current.withBiliStreams(activeVideo, safeAudio),
                toastMessage = "音轨兼容降级 · ${safeAudio.label}",
                triedAudioId = activeAudio?.id,
            )
        }
    }

    // Step 2: Same quality tier alternate codec (e.g. DV/AV1/HEVC -> AVC)
    if (activeVideo != null && activeVideo.fallbackVariants.isNotEmpty()) {
        val nextVariant =
            activeVideo.fallbackVariants.firstOrNull { v ->
                v.url.isNotBlank() && v.url != current.url && v.url !in triedVideoUrls
            }
        if (nextVariant != null) {
            val swappedOption =
                activeVideo.copy(
                    codecs = nextVariant.codecs,
                    codecLabel = nextVariant.codecLabel,
                    bandwidth = nextVariant.bandwidth,
                    url = nextVariant.url,
                    urls = nextVariant.urls,
                    width = if (nextVariant.width > 0) nextVariant.width else activeVideo.width,
                    height = if (nextVariant.height > 0) nextVariant.height else activeVideo.height,
                    fps = nextVariant.fps.ifBlank { activeVideo.fps },
                )
            val updatedOptions =
                current.videoOptions.map { if (it.qn == activeVideo.qn) swappedOption else it }
            val nextItem = current.item.copy(colorHint = biliColorHintForOption(swappedOption))
            val nextTarget =
                PlaybackTarget(
                    source = current.source,
                    item = nextItem,
                    url = swappedOption.url,
                    headers = current.headers,
                    audio = current.audio,
                    titles = current.titles,
                    title = current.title,
                    videoOptions = updatedOptions,
                    audioOptions = current.audioOptions,
                    selectedVideoQn = swappedOption.qn,
                    selectedAudioId = current.selectedAudioId,
                    externalSubs = current.externalSubs,
                    episodeQueue = current.episodeQueue,
                    seriesSeasons = current.seriesSeasons,
                    selectedSeasonId = current.selectedSeasonId,
                    videoUrls = swappedOption.urls,
                    audioUrls = current.audioUrls,
                    chunkedRange = current.chunkedRange,
                    isPreview = current.isPreview,
                    previewNotice = current.previewNotice,
                    skipSegments = current.skipSegments,
                    externalIds = current.externalIds,
                    seekPreview = current.seekPreview,
                    pluginPlayback = current.pluginPlayback,
                )
            return DecodeFallbackResult(
                target = nextTarget,
                toastMessage = "已切换兼容编码 · ${swappedOption.shortLabel} ${swappedOption.codecLabel}",
                triedVideoUrl = current.url,
            )
        }
    }

    // Step 3: Even for general decode/container error, try dropping FLAC/Dolby audio to AAC
    val safeAudio = findSafeAacAudio()
    if (safeAudio != null) {
        return DecodeFallbackResult(
            target = current.withBiliStreams(activeVideo, safeAudio),
            toastMessage = "音轨兼容降级 · ${safeAudio.label}",
            triedAudioId = activeAudio?.id,
        )
    }

    // Step 4: Step down one video quality tier (e.g. 8K -> 4K -> 1080P60 -> 1080P)
    val curQn = current.selectedVideoQn
    val lowerOpt =
        current.videoOptions
            .filter { it.qn < curQn && it.url.isNotBlank() && it.url !in triedVideoUrls }
            .maxByOrNull { it.qn }
    if (lowerOpt != null) {
        val nextItem = current.item.copy(colorHint = biliColorHintForOption(lowerOpt))
        return DecodeFallbackResult(
            target = current.withBiliStreams(lowerOpt, activeAudio, itemOverride = nextItem),
            toastMessage = "硬解兼容降级 · ${lowerOpt.shortLabel}",
            triedVideoUrl = current.url,
        )
    }

    return null
}
