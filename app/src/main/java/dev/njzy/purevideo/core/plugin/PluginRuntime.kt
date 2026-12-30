package dev.njzy.purevideo.core.plugin

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.njzy.purevideo.core.model.*

/**
 * Sandboxed QuickJS-ng execution container for a single `(pluginId, sourceId)` instance.
 * Bridges PureVideo Plugin API v1 JSON contracts to strongly-typed PureVideo models.
 */
class PluginRuntime(
    val manifest: PluginManifest,
    scriptCode: String,
    val sourceId: String,
    private val hostBridge: PureVideoHostBridge,
    engineFactory: (HostBridgeCallback) -> JsEngine = { cb -> QuickJsEngine(cb) },
) : AutoCloseable {
    private val gson = Gson()
    private val engine: JsEngine = engineFactory(hostBridge)

    init {
        try {
            engine.eval(PUREVIDEO_JS_PRELUDE, "<purevideo-prelude>", timeoutMs = 5_000L)
            engine.eval(scriptCode, "${manifest.id}/${manifest.entry}", timeoutMs = 10_000L)
            val check =
                engine.eval(
                    """
                    (function() {
                      var p = globalThis.PureVideoPlugin;
                      if (!p || typeof p !== "object") {
                        throw new Error("Plugin did not register globalThis.PureVideoPlugin");
                      }
                      return "ok";
                    })()
                    """.trimIndent(),
                    "<plugin-verify>",
                    timeoutMs = 5_000L,
                )
            require(check == "ok") { "Plugin initialization check failed" }
        } catch (e: Throwable) {
            runCatching { engine.close() }
            throw e
        }
    }

    private fun invokeMethod(
        methodName: String,
        argsObj: JsonObject = JsonObject(),
        timeoutMs: Long = 20_000L,
        optional: Boolean = false,
    ): JsonObject? {
        val argsLiteral = gson.toJson(argsObj)
        val callScript =
            """
            (function() {
              var plugin = globalThis.PureVideoPlugin;
              var fn = plugin && plugin[${gson.toJson(methodName)}];
              if (typeof fn !== "function") {
                if (${if (optional) "true" else "false"}) return null;
                throw new Error("Plugin missing required method: $methodName");
              }
              return fn.call(plugin, $argsLiteral);
            })()
            """.trimIndent()
        val raw = engine.eval(callScript, "${manifest.id}.$methodName", timeoutMs = timeoutMs).trim()
        if (raw.isEmpty() || raw == "null") return null
        val parsed = JsonParser.parseString(raw)
        return if (parsed.isJsonObject) parsed.asJsonObject else null
    }

    fun getTabs(): PluginTabsResult {
        val obj = invokeMethod("getTabs", optional = true) ?: return PluginTabsResult(
            tabs = listOf(PluginTabSpec("home", "推荐", refreshLabel = "换一换")),
        )
        val tabs =
            obj.get("tabs")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val o = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val id = o.optStr("id")
                    val name = o.optStr("name")
                    if (id.isBlank() || name.isBlank()) null
                    else
                        PluginTabSpec(
                            id = id,
                            name = name,
                            type = o.optStr("type"),
                            hasLeftRail = o.optBool("hasLeftRail", false),
                            refreshLabel = o.optStr("refreshLabel"),
                        )
                }
                .orEmpty()
                .ifEmpty { listOf(PluginTabSpec("home", "推荐")) }
        val rail =
            obj.get("personalRail")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val o = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val id = o.optStr("id")
                    val label = o.optStr("label")
                    if (id.isBlank() || label.isBlank()) null
                    else PluginRailItemSpec(id = id, label = label, icon = o.optStr("icon"))
                }
                .orEmpty()
        return PluginTabsResult(tabs = tabs, personalRail = rail)
    }

    fun getFeed(
        tabId: String,
        sectionId: String = "",
        filterId: String = "",
        cursor: String = "",
        refresh: Boolean = false,
        seenIds: List<String> = emptyList(),
    ): Page {
        val args =
            JsonObject().apply {
                addProperty("tabId", tabId)
                addProperty("sectionId", sectionId)
                addProperty("filterId", filterId)
                addProperty("cursor", cursor)
                addProperty("refresh", refresh)
                if (seenIds.isNotEmpty()) {
                    val arr = JsonArray()
                    seenIds.take(120).forEach { arr.add(it) }
                    add("seenIds", arr)
                }
            }
        val obj = invokeMethod("getFeed", args) ?: return Page(emptyList())
        return parsePageObject(obj)
    }

    fun search(query: String, cursor: String = "", filterId: String = ""): Page {
        val args =
            JsonObject().apply {
                addProperty("query", query)
                addProperty("cursor", cursor)
                if (filterId.isNotBlank()) addProperty("filterId", filterId)
            }
        val obj = invokeMethod("search", args, optional = true) ?: return Page(emptyList())
        return parsePageObject(obj)
    }

    fun getChannel(channelId: String, cursor: String = ""): Page {
        val args =
            JsonObject().apply {
                addProperty("channelId", channelId)
                addProperty("cursor", cursor)
            }
        val obj = invokeMethod("getChannel", args, optional = true) ?: return Page(emptyList())
        return parsePageObject(obj)
    }

    fun getDetail(itemId: String): Page {
        val args = JsonObject().apply { addProperty("itemId", itemId) }
        val obj = invokeMethod("getDetail", args) ?: return Page(emptyList())
        return parsePageObject(obj)
    }

    fun getAuthState(verify: Boolean = false): PluginAuthState {
        val args = JsonObject().apply { if (verify) addProperty("verify", true) }
        val obj = invokeMethod("getAuthState", args, optional = true) ?: return PluginAuthState()
        return parseAuthState(obj)
    }

    fun beginAuth(method: String = ""): PluginAuthSession {
        val args = JsonObject().apply { if (method.isNotBlank()) addProperty("method", method) }
        val obj =
            invokeMethod("beginAuth", args)
                ?: throw QuickJsException("插件未返回授权会话信息")
        return PluginAuthSession(
            method = obj.optStr("method", "webview"),
            sessionId = obj.optStr("sessionId"),
            loginUrl = obj.optStr("loginUrl"),
            successCookieNames = obj.optStringList("successCookieNames"),
            targetCookieDomains = obj.optStringList("targetCookieDomains"),
            verificationUrl = obj.optStr("verificationUrl"),
            userCode = obj.optStr("userCode"),
            pollIntervalMs = obj.optLong("pollIntervalMs", 5000L).coerceIn(2000L, 30_000L),
            expiresInSec = obj.optInt("expiresInSec", 600),
            instructions = obj.optStr("instructions"),
            alternateMethod = obj.optStr("alternateMethod"),
        )
    }

    fun pollAuth(sessionId: String): PluginAuthPollResult {
        val args = JsonObject().apply { addProperty("sessionId", sessionId) }
        val obj = invokeMethod("pollAuth", args, optional = true)
            ?: return PluginAuthPollResult(status = "pending")
        val stateObj = obj.get("authState")?.takeIf { it.isJsonObject }?.asJsonObject
        val nextInterval = obj.optLong("pollIntervalMs", 0L).let { if (it > 0L) it.coerceIn(2000L, 60_000L) else 0L }
        return PluginAuthPollResult(
            status = obj.optStr("status", "pending"),
            message = obj.optStr("message"),
            authState = stateObj?.let(::parseAuthState),
            pollIntervalMs = nextInterval,
        )
    }

    fun completeWebAuth(cookies: Map<String, String>, url: String = ""): PluginAuthState {
        val args =
            JsonObject().apply {
                addProperty("url", url)
                val cookieObj = JsonObject()
                cookies.forEach { (k, v) -> cookieObj.addProperty(k, v) }
                add("cookies", cookieObj)
            }
        val obj = invokeMethod("completeWebAuth", args) ?: return PluginAuthState()
        return parseAuthState(obj)
    }

    fun signOut() {
        invokeMethod("signOut", optional = true)
    }

    fun resolvePlayback(itemId: String, qualityId: String = ""): PluginPlaybackDescriptor {
        val args =
            JsonObject().apply {
                addProperty("itemId", itemId)
                if (qualityId.isNotBlank()) addProperty("qualityId", qualityId)
            }
        val obj =
            invokeMethod("resolvePlayback", args, timeoutMs = 25_000L)
                ?: throw QuickJsException("插件未能解析播放地址")
        return parsePlaybackDescriptor(obj)
    }

    fun reportProgress(
        itemId: String,
        positionMs: Long,
        durationMs: Long,
        state: String,
        trackingToken: String = "",
    ): Boolean {
        val args =
            JsonObject().apply {
                addProperty("itemId", itemId)
                addProperty("positionMs", positionMs.coerceAtLeast(0L))
                addProperty("durationMs", durationMs.coerceAtLeast(0L))
                addProperty("state", state)
                if (trackingToken.isNotBlank()) addProperty("trackingToken", trackingToken)
            }
        val obj = invokeMethod("reportProgress", args, optional = true, timeoutMs = 10_000L)
        return obj?.optBool("ok", true) ?: false
    }

    fun refreshPoToken(itemId: String, force: Boolean = true): String {
        val args =
            JsonObject().apply {
                addProperty("itemId", itemId)
                addProperty("force", force)
            }
        val obj = invokeMethod("refreshPoToken", args, optional = true, timeoutMs = 30_000L)
        return obj?.optStr("poToken").orEmpty()
    }

    fun getInteractions(itemId: String = "", channelId: String = ""): PluginInteractionState? {
        val args =
            JsonObject().apply {
                if (itemId.isNotBlank()) addProperty("itemId", itemId)
                if (channelId.isNotBlank()) addProperty("channelId", channelId)
            }
        val obj = invokeMethod("getInteractions", args, optional = true, timeoutMs = 15_000L) ?: return null
        return parseInteractionState(obj)
    }

    fun performAction(
        action: String,
        itemId: String = "",
        channelId: String = "",
        active: Boolean = true,
    ): PluginActionResult {
        val args =
            JsonObject().apply {
                addProperty("action", action)
                if (itemId.isNotBlank()) addProperty("itemId", itemId)
                if (channelId.isNotBlank()) addProperty("channelId", channelId)
                addProperty("active", active)
            }
        val obj =
            invokeMethod("performAction", args, optional = true, timeoutMs = 15_000L)
                ?: return PluginActionResult(ok = false, message = "当前插件不支持该互动操作")
        val stateObj = obj.get("state")?.takeIf { it.isJsonObject }?.asJsonObject
        return PluginActionResult(
            ok = obj.optBool("ok", false),
            requiresAuth = obj.optBool("requiresAuth", false),
            message = obj.optStr("message"),
            state = stateObj?.let(::parseInteractionState),
        )
    }

    fun getComments(
        itemId: String,
        sort: String = "",
        cursor: String = "",
    ): PluginCommentsPage {
        val args =
            JsonObject().apply {
                addProperty("itemId", itemId)
                if (sort.isNotBlank()) addProperty("sort", sort)
                if (cursor.isNotBlank()) addProperty("cursor", cursor)
            }
        val obj =
            invokeMethod("getComments", args, optional = true, timeoutMs = 20_000L)
                ?: return PluginCommentsPage()
        return parseCommentsPage(obj)
    }

    fun getCommentReplies(
        itemId: String,
        commentId: String,
        cursor: String = "",
    ): PluginCommentsPage {
        val args =
            JsonObject().apply {
                addProperty("itemId", itemId)
                addProperty("commentId", commentId)
                if (cursor.isNotBlank()) addProperty("cursor", cursor)
            }
        val obj =
            invokeMethod("getCommentReplies", args, optional = true, timeoutMs = 20_000L)
                ?: return PluginCommentsPage()
        return parseCommentsPage(obj)
    }

    fun pollLiveChat(
        itemId: String,
        cursor: String = "",
    ): PluginLiveChatBatch {
        val args =
            JsonObject().apply {
                addProperty("itemId", itemId)
                if (cursor.isNotBlank()) addProperty("cursor", cursor)
            }
        val obj =
            invokeMethod("pollLiveChat", args, optional = true, timeoutMs = 15_000L)
                ?: return PluginLiveChatBatch(ended = true)
        val messages =
            obj.get("messages")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val m = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val text = m.optStr("text").ifBlank { m.optStr("content") }.trim()
                    if (text.isEmpty()) return@mapNotNull null
                    val id =
                        m.optStr("id")
                            .ifBlank { "${m.optLong("timestampMs", 0L)}:${m.optStr("authorName")}:$text" }
                    PluginLiveChatMessage(
                        id = id,
                        authorName = m.optStr("authorName").ifBlank { m.optStr("author") },
                        authorAvatar = m.optStr("authorAvatar").ifBlank { m.optStr("avatar") },
                        authorBadge = m.optStr("authorBadge").ifBlank { m.optStr("badge") },
                        text = text,
                        color = parsePluginColorInt(m, "color", 0xFFFFFF),
                        highlightLabel = m.optStr("highlightLabel").ifBlank { m.optStr("amount") },
                        highlightColor = parsePluginColorInt(m, "highlightColor", 0),
                        timestampMs = m.optLong("timestampMs", 0L),
                        mode = m.optInt("mode", 1).takeIf { it in listOf(1, 4, 5) } ?: 1,
                    )
                }
                .orEmpty()
        return PluginLiveChatBatch(
            messages = messages,
            nextCursor = obj.optStr("nextCursor").ifBlank { obj.optStr("cursor") },
            pollIntervalMs = obj.optLong("pollIntervalMs", 3_000L).coerceIn(1_200L, 15_000L),
            ended = obj.optBool("ended", false),
            message = obj.optStr("message"),
        )
    }

    override fun close() {
        engine.close()
    }

    private fun parseAuthState(obj: JsonObject): PluginAuthState =
        PluginAuthState(
            isLoggedIn = obj.optBool("isLoggedIn", false),
            accountId = obj.optStr("accountId"),
            accountName = obj.optStr("accountName"),
            avatar = obj.optStr("avatar"),
            subtitle = obj.optStr("subtitle"),
            loginExpired = obj.optBool("loginExpired", false),
            authMethod = obj.optStr("authMethod"),
        )

    private fun parseEntry(o: JsonObject): Entry {
        val art = o.optStr("art").ifBlank { o.optStr("cover") }
        val banner = o.optStr("banner").ifBlank { o.optStr("hdCover") }.ifBlank { art }
        val artFallback = o.optStr("artFallback").ifBlank { o.optStr("fallbackArt") }
        val colorHintObj = o.get("colorHint")?.takeIf { it.isJsonObject }?.asJsonObject
        val colorHint =
            colorHintObj?.let { ch ->
                VideoColorHint(
                    sampleMimeType = ch.optStr("sampleMimeType"),
                    codecs = ch.optStr("codecs"),
                    colorSpace = ch.optInt("colorSpace", -1),
                    colorTransfer = ch.optInt("colorTransfer", -1),
                    colorRange = ch.optInt("colorRange", -1),
                    hdrFormatTag = ch.optStr("hdrFormatTag"),
                )
            }
        return Entry(
            id = o.optStr("id"),
            name = o.optStr("name").ifBlank { o.optStr("title") },
            art = art,
            banner = banner,
            artFallback = artFallback,
            note = o.optStr("note").ifBlank { o.optStr("description") },
            folder = o.optBool("folder", false),
            version = o.optStr("version"),
            progress = o.optLong("progress", o.optLong("progressMs", 0L)),
            duration = o.optLong("duration", o.optLong("durationMs", 0L)),
            tags = o.optStringList("tags"),
            itemType = o.optStr("itemType"),
            subtitle = o.optStr("subtitle"),
            seriesId = o.optStr("seriesId"),
            year = o.optInt("year", 0),
            rating = o.optStr("rating"),
            colorHint = colorHint,
            authorName = o.optStr("authorName").ifBlank { o.optStr("channelName") },
            authorAvatar = o.optStr("authorAvatar").ifBlank { o.optStr("channelAvatar") },
            authorMid = o.optStr("authorMid").ifBlank { o.optStr("channelId") },
            viewText = o.optStr("viewText"),
            badge = o.optStr("badge"),
        )
    }

    private fun parsePageObject(obj: JsonObject): Page {
        val sections =
            obj.get("sections")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val sObj = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val entries =
                        sObj.get("entries")
                            ?.takeIf { it.isJsonArray }
                            ?.asJsonArray
                            ?.mapNotNull { eEl ->
                                eEl?.takeIf { it.isJsonObject }?.asJsonObject?.let(::parseEntry)
                                    ?.takeIf { it.id.isNotBlank() }
                            }
                            .orEmpty()
                    Section(
                        name = sObj.optStr("name"),
                        entries = entries,
                        wide = sObj.optBool("wide", true),
                        action = sObj.optStr("action", "detail"),
                        grid = sObj.optBool("grid", true),
                        total = sObj.optInt("total", entries.size),
                    )
                }
                .orEmpty()

        val heroObj = obj.get("hero")?.takeIf { it.isJsonObject }?.asJsonObject
        val hero = heroObj?.let(::parseEntry)

        val filters = parseNodesArray(obj.get("filters"))
        val nodes = parseNodesArray(obj.get("nodes"))
        val leftRailItems = parseNodesArray(obj.get("leftRailItems"))

        val profileObj = obj.get("profileHeader")?.takeIf { it.isJsonObject }?.asJsonObject
        val profileHeader =
            profileObj?.let { p ->
                AccountProfileHeader(
                    mid = p.optStr("id").ifBlank { p.optStr("mid") },
                    name = p.optStr("name"),
                    avatar = p.optStr("avatar"),
                    sign = p.optStr("subtitle").ifBlank { p.optStr("sign") },
                    isLoggedIn = p.optBool("isLoggedIn", false),
                    loginExpired = p.optBool("loginExpired", false),
                )
            }

        val cursor = obj.optStr("cursor")
        val hasNext = obj.optBool("next", obj.optBool("hasNext", cursor.isNotBlank()))
        val interactionsObj = obj.get("interactions")?.takeIf { it.isJsonObject }?.asJsonObject
        val pluginInteractions = interactionsObj?.let(::parseInteractionState)

        return Page(
            sections = sections,
            hero = hero,
            next = hasNext,
            nodes = nodes,
            total = obj.optInt("total", 0),
            cursor = cursor,
            filters = filters,
            selectedFilterId = obj.optStr("selectedFilterId"),
            profileHeader = profileHeader,
            leftRailItems = leftRailItems,
            pluginInteractions = pluginInteractions,
        )
    }

    private fun parseInteractionState(obj: JsonObject): PluginInteractionState =
        PluginInteractionState(
            liked = obj.optBool("liked", false),
            likeCountText = obj.optStr("likeCountText"),
            subscribed = obj.optBool("subscribed", false),
            subscriberCountText = obj.optStr("subscriberCountText"),
            saved = obj.optBool("saved", false),
            saveLabel = obj.optStr("saveLabel", "稍后再看").ifBlank { "稍后再看" },
            channelId = obj.optStr("channelId"),
            channelName = obj.optStr("channelName"),
            canLike = obj.optBool("canLike", true),
            canSubscribe = obj.optBool("canSubscribe", true),
            canSave = obj.optBool("canSave", true),
            requiresAuth = obj.optBool("requiresAuth", false),
            message = obj.optStr("message"),
        )

    private fun parseCommentsPage(obj: JsonObject): PluginCommentsPage {
        val items =
            obj.get("items")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val c = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val content = c.optStr("content").ifBlank { c.optStr("text") }.trim()
                    if (content.isEmpty()) return@mapNotNull null
                    val id = c.optStr("id").ifBlank { "${c.optStr("authorName")}:${content.hashCode()}" }
                    PluginComment(
                        id = id,
                        authorName = c.optStr("authorName").ifBlank { c.optStr("author") },
                        authorAvatar = c.optStr("authorAvatar").ifBlank { c.optStr("avatar") },
                        authorId = c.optStr("authorId").ifBlank { c.optStr("channelId") },
                        authorBadge = c.optStr("authorBadge").ifBlank { c.optStr("badge") },
                        isCreator = c.optBool("isCreator", false),
                        isPinned = c.optBool("isPinned", false),
                        content = content,
                        publishedText = c.optStr("publishedText").ifBlank { c.optStr("timeText") },
                        likeCountText = c.optStr("likeCountText").ifBlank { c.optStr("likes") },
                        liked = c.optBool("liked", false),
                        replyCount = c.optInt("replyCount", 0).coerceAtLeast(0),
                        replyCursor = c.optStr("replyCursor"),
                    )
                }
                .orEmpty()
        val sorts =
            obj.get("sortOptions")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val s = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val sid = s.optStr("id")
                    val lbl = s.optStr("label").ifBlank { s.optStr("name") }
                    if (sid.isBlank() || lbl.isBlank()) null else PluginSortOption(sid, lbl)
                }
                .orEmpty()
        val cursor = obj.optStr("cursor").ifBlank { obj.optStr("nextCursor") }
        return PluginCommentsPage(
            items = items,
            totalText = obj.optStr("totalText"),
            cursor = cursor,
            hasMore = obj.optBool("hasMore", cursor.isNotBlank()),
            sortOptions = sorts,
            activeSort = obj.optStr("activeSort", sorts.firstOrNull()?.id ?: "top"),
            commentsDisabled = obj.optBool("commentsDisabled", false),
            message = obj.optStr("message"),
        )
    }

    private fun parsePluginColorInt(obj: JsonObject, key: String, defaultColor: Int): Int {
        val el = obj.get(key) ?: return defaultColor
        if (el.isJsonNull) return defaultColor
        if (el.isJsonPrimitive) {
            val prim = el.asJsonPrimitive
            if (prim.isNumber) return runCatching { prim.asLong.toInt() }.getOrDefault(defaultColor)
            val str = prim.asString.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
            if (str.length == 6 || str.length == 8) {
                return runCatching { str.toLong(16).toInt() }.getOrDefault(defaultColor)
            }
        }
        return defaultColor
    }

    private fun parseNodesArray(el: com.google.gson.JsonElement?): List<NavigationNode> {
        val arr = el?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            val o = item?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = o.optStr("id")
            val name = o.optStr("name").ifBlank { o.optStr("label") }
            if (id.isBlank() || name.isBlank()) null
            else NavigationNode(id = id, name = name, type = o.optStr("type").ifBlank { o.optStr("icon") })
        }
    }

    private fun parseFormatSpec(o: JsonObject): PluginFormatSpec =
        PluginFormatSpec(
            itag = o.optInt("itag", 0),
            lastModified = o.optLong("lastModified", 0L),
            xtags = o.optStr("xtags"),
            mimeType = o.optStr("mimeType"),
            codecs = o.optStr("codecs"),
            width = o.optInt("width", 0),
            height = o.optInt("height", 0),
            fps = o.optInt("fps", 0),
            bitrate = o.optLong("bitrate", o.optLong("bandwidth", 0L)),
            qualityId = o.optStr("qualityId").ifBlank { o.optInt("itag", 0).takeIf { it > 0 }?.toString().orEmpty() },
            label = o.optStr("label"),
            shortLabel = o.optStr("shortLabel"),
            url = o.optStr("url"),
            urls = o.optStringList("urls").ifEmpty { listOfNotNull(o.optStr("url").takeIf { it.isNotBlank() }) },
            isAudio = o.optBool("isAudio", false),
            isHdr = o.optBool("isHdr", false),
            hdrTag = o.optStr("hdrTag"),
            colorSpace = o.optInt("colorSpace", -1),
            colorTransfer = o.optInt("colorTransfer", -1),
            colorRange = o.optInt("colorRange", -1),
            audioTrackId = o.optStr("audioTrackId"),
            initRangeStart = o.optLong("initRangeStart", -1L),
            initRangeEnd = o.optLong("initRangeEnd", -1L),
            indexRangeStart = o.optLong("indexRangeStart", -1L),
            indexRangeEnd = o.optLong("indexRangeEnd", -1L),
            durationMs = o.optLong("durationMs", 0L),
        )

    private fun parsePlaybackDescriptor(obj: JsonObject): PluginPlaybackDescriptor {
        val transport = PluginStreamTransport.parse(obj.optStr("transport", "PROGRESSIVE"))
        val headers = linkedMapOf<String, String>()
        obj.get("headers")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { (k, v) ->
            if (!v.isJsonNull) headers[k] = v.asString
        }
        val videoOptions =
            obj.get("videoOptions")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { it?.takeIf { e -> e.isJsonObject }?.asJsonObject?.let(::parseFormatSpec) }
                .orEmpty()
        val audioOptions =
            obj.get("audioOptions")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { it?.takeIf { e -> e.isJsonObject }?.asJsonObject?.let(::parseFormatSpec) }
                .orEmpty()
        val subtitles =
            obj.get("subtitles")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { el ->
                    val s = el?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val url = s.optStr("url")
                    if (url.isBlank()) null
                    else
                        PluginSubtitleSpec(
                            url = url,
                            label = s.optStr("label", "字幕"),
                            language = s.optStr("language"),
                            mimeType = s.optStr("mimeType"),
                            isDefault = s.optBool("isDefault", false),
                        )
                }
                .orEmpty()

        val sabrObj = obj.get("sabr")?.takeIf { it.isJsonObject }?.asJsonObject
        val sabr =
            sabrObj?.let { sb ->
                val ciObj = sb.get("clientInfo")?.takeIf { it.isJsonObject }?.asJsonObject
                val clientInfo =
                    if (ciObj != null) {
                        PluginSabrClientInfo(
                            clientName = ciObj.optInt("clientName", 1),
                            clientVersion = ciObj.optStr("clientVersion", "2.20250401.01.00"),
                            osName = ciObj.optStr("osName", "Android"),
                            osVersion = ciObj.optStr("osVersion", "15"),
                            deviceMake = ciObj.optStr("deviceMake"),
                            deviceModel = ciObj.optStr("deviceModel"),
                            hl = ciObj.optStr("hl", "zh-CN"),
                        )
                    } else {
                        PluginSabrClientInfo()
                    }
                val sVideoFormats =
                    sb.get("videoFormats")
                        ?.takeIf { it.isJsonArray }
                        ?.asJsonArray
                        ?.mapNotNull { it?.takeIf { e -> e.isJsonObject }?.asJsonObject?.let(::parseFormatSpec) }
                        .orEmpty()
                val sAudioFormats =
                    sb.get("audioFormats")
                        ?.takeIf { it.isJsonArray }
                        ?.asJsonArray
                        ?.mapNotNull { it?.takeIf { e -> e.isJsonObject }?.asJsonObject?.let(::parseFormatSpec) }
                        .orEmpty()
                PluginSabrSpec(
                    serverAbrStreamingUrl = sb.optStr("serverAbrStreamingUrl"),
                    videoPlaybackUstreamerConfig = sb.optStr("videoPlaybackUstreamerConfig"),
                    poToken = sb.optStr("poToken"),
                    durationMs = sb.optLong("durationMs", obj.optLong("durationMs", 0L)),
                    videoFormats = sVideoFormats,
                    audioFormats = sAudioFormats,
                    selectedVideoItag = sb.optInt("selectedVideoItag", sVideoFormats.firstOrNull()?.itag ?: 0),
                    selectedAudioItag = sb.optInt("selectedAudioItag", sAudioFormats.firstOrNull()?.itag ?: 0),
                    clientInfo = clientInfo,
                    isLive = sb.optBool("isLive", obj.optBool("isLive", false)),
                )
            }

        return PluginPlaybackDescriptor(
            transport = transport,
            videoUrl = obj.optStr("videoUrl").ifBlank { obj.optStr("url") },
            audioUrl = obj.optStr("audioUrl"),
            videoUrls = obj.optStringList("videoUrls"),
            audioUrls = obj.optStringList("audioUrls"),
            headers = headers,
            durationMs = obj.optLong("durationMs", 0L),
            isLive = obj.optBool("isLive", false),
            selectedQualityId = obj.optStr("selectedQualityId"),
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            subtitles = subtitles,
            sabr = sabr,
            fallbackVideoUrl = obj.optStr("fallbackVideoUrl"),
            fallbackAudioUrl = obj.optStr("fallbackAudioUrl"),
            trackingToken = obj.optStr("trackingToken"),
            chunkedRange = obj.optBool("chunkedRange", transport == PluginStreamTransport.DUAL_STREAM),
        )
    }
}
