package com.roblox.cloner

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin Android Binary XML (`ResXMLTree`) parser & serializer tailored for
 * cloning Roblox / Delta APK manifests cleanly:
 * - Preserves XML namespaces, UTF-8 / UTF-16 string pools, and Android attribute Resource IDs.
 * - Supports rewriting `<manifest package="...">`, `<application android:label>`, `<provider android:authorities>`,
 *   custom `<permission>` / `<uses-permission>`, `<uses-permission android:name="SYSTEM_ALERT_WINDOW"/>`,
 *   <provider CloneBootstrapProvider>, and `<meta-data>` entries.
 */
object AxmlBinaryEditor {

    private const val CHUNK_AXML_FILE = 0x0003
    private const val CHUNK_STRING_POOL = 0x0001
    private const val CHUNK_RESOURCE_IDS = 0x0180
    private const val CHUNK_XML_START_NAMESPACE = 0x0100
    private const val CHUNK_XML_END_NAMESPACE = 0x0101
    private const val CHUNK_XML_START_TAG = 0x0102
    private const val CHUNK_XML_END_TAG = 0x0103
    private const val CHUNK_XML_TEXT = 0x0104

    private const val UTF8_FLAG = 0x00000100

    private const val TYPE_NULL = 0x00
    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    data class AxmlAttr(
        var ns: String?,
        var name: String,
        var resId: Int,
        var rawValue: String?,
        var valueType: Int,
        var intData: Int,
        var strData: String?
    )

    sealed class XmlEvent {
        data class StartNs(val line: Int, val comment: String?, val prefix: String?, val uri: String?) : XmlEvent()
        data class EndNs(val line: Int, val comment: String?, val prefix: String?, val uri: String?) : XmlEvent()
        data class StartTag(
            val line: Int,
            val comment: String?,
            var ns: String?,
            var name: String,
            val attrs: MutableList<AxmlAttr>,
            var idIdx: Int = -1,
            var classIdx: Int = -1,
            var styleIdx: Int = -1
        ) : XmlEvent()
        data class EndTag(val line: Int, val comment: String?, var ns: String?, var name: String) : XmlEvent()
        data class Text(val line: Int, val comment: String?, val text: String) : XmlEvent()
    }

    data class PatchConfig(
        val origPkg: String,
        val newPkg: String,
        val newLabel: String,
        val slotNumber: Int,
        val floatingEnabled: Boolean,
        val spoofIdentity: Boolean,
        val keepAwake: Boolean,
        val badgeColorArgb: Int,
        val tileIndex: Int,
        val tileTotal: Int,
        val spoofedAndroidId: String,
        val headlessMode: Boolean = false
    )

    fun readManifestPackage(axmlBytes: ByteArray): String? {
        return runCatching {
            val doc = parse(axmlBytes)
            doc.manifestPackage.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun patchManifest(axmlBytes: ByteArray, cfg: PatchConfig): ByteArray {
        val doc = parse(axmlBytes)
        val existingPermNames = HashSet<String>()
        var insideApplication = false
        var insideManifest = false
        var manifestInjectedPerm = false
        var appInjectedMeta = false

        val origPkg = doc.manifestPackage.ifBlank { cfg.origPkg }
        val patchedEvents = mutableListOf<XmlEvent>()

        fun rewriteAuthority(auth: String): String {
            return auth.split(";").joinToString(";") { part ->
                val p = part.trim()
                when {
                    p == origPkg -> cfg.newPkg
                    p.startsWith("$origPkg.") -> cfg.newPkg + p.removePrefix(origPkg)
                    p.startsWith("${origPkg}_") -> cfg.newPkg + p.removePrefix(origPkg)
                    p.contains(origPkg) -> p.replace(origPkg, cfg.newPkg)
                    else -> "${cfg.newPkg}.clone.${p.replace(':', '_')}"
                }
            }
        }

        fun rewritePermissionName(perm: String): String {
            if (perm.startsWith("android.permission.") ||
                perm.startsWith("com.android.vending.") ||
                perm.startsWith("com.google.android.providers.")
            ) {
                return perm
            }
            return when {
                perm.startsWith("${origPkg}_") -> cfg.newPkg + perm.removePrefix(origPkg)
                perm.startsWith("$origPkg.") -> cfg.newPkg + perm.removePrefix(origPkg)
                perm.contains(origPkg) -> perm.replace(origPkg, cfg.newPkg)
                perm.contains(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") ->
                    "${cfg.newPkg}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
                perm.startsWith("com.google.android.") || perm.startsWith("com.samsung.") ->
                    "${cfg.newPkg}_$perm"
                else -> perm
            }
        }

        fun setOrReplaceStrAttr(tag: XmlEvent.StartTag, name: String, resId: Int, value: String, ns: String? = ANDROID_NS) {
            val idx = tag.attrs.indexOfFirst { it.name == name && (ns == null || it.ns == ns) }
            val attr = AxmlAttr(ns, name, resId, value, TYPE_STRING, 0, value)
            if (idx >= 0) tag.attrs[idx] = attr else tag.attrs.add(attr)
        }

        fun setOrReplaceBoolAttr(tag: XmlEvent.StartTag, name: String, resId: Int, value: Boolean, ns: String? = ANDROID_NS) {
            val idx = tag.attrs.indexOfFirst { it.name == name && (ns == null || it.ns == ns) }
            val attr = AxmlAttr(ns, name, resId, null, TYPE_INT_BOOLEAN, if (value) -1 else 0, null)
            if (idx >= 0) tag.attrs[idx] = attr else tag.attrs.add(attr)
        }

        val hasMultiResumeMeta = doc.events.any { event ->
            event is XmlEvent.StartTag && event.name == "meta-data" &&
                event.attrs.any { it.name == "name" && it.ns == ANDROID_NS && it.strData == "android.allow_multiple_resumed_activities" }
        }

        for (ev in doc.events) {
            when (ev) {
                is XmlEvent.StartTag -> {
                    when (ev.name) {
                        "manifest" -> {
                            insideManifest = true
                            val pkgAttr = ev.attrs.firstOrNull { it.name == "package" && it.ns.isNullOrEmpty() }
                            if (pkgAttr != null) {
                                pkgAttr.strData = cfg.newPkg
                                pkgAttr.rawValue = cfg.newPkg
                            }
                            patchedEvents.add(ev)
                        }
                        "uses-permission", "uses-permission-sdk-23", "permission" -> {
                            val nameAttr = ev.attrs.firstOrNull { it.name == "name" && it.ns == ANDROID_NS }
                            val rawName = nameAttr?.strData ?: nameAttr?.rawValue ?: ""
                            if (rawName.isNotEmpty()) {
                                val nextName = rewritePermissionName(rawName)
                                existingPermNames.add(nextName)
                                nameAttr?.strData = nextName
                                nameAttr?.rawValue = nextName
                            }
                            patchedEvents.add(ev)
                        }
                        "application" -> {
                            insideApplication = true
                            // Floating windows removed — do not inject SYSTEM_ALERT_WINDOW.
                            manifestInjectedPerm = true
                            setOrReplaceStrAttr(ev, "label", 0x01010001, cfg.newLabel)
                            // Allow concurrent multi-display execution without Android calling onPause() on other clones.
                            setOrReplaceBoolAttr(ev, "resizeableActivity", 0x010104f6, true)
                            patchedEvents.add(ev)
                        }
                        "activity" -> {
                            // Preserve the game's orientation policy while enabling multi-display resume
                            // and keeping clone tasks completely out of Android's Recent Apps overview.
                            setOrReplaceBoolAttr(ev, "resizeableActivity", 0x010104f6, true)
                            setOrReplaceBoolAttr(ev, "excludeFromRecents", 0x01010017, true)
                            patchedEvents.add(ev)
                        }
                        "category" -> {
                            val nameAttr = ev.attrs.firstOrNull { it.name == "name" && it.ns == ANDROID_NS }
                            val rawName = nameAttr?.strData ?: nameAttr?.rawValue ?: ""
                            if (cfg.headlessMode && rawName == "android.intent.category.LAUNCHER") {
                                // Hide headless Live clones from home screen (exact Eys Hub behavior)!
                                nameAttr?.strData = "android.intent.category.DEFAULT"
                                nameAttr?.rawValue = "android.intent.category.DEFAULT"
                            }
                            patchedEvents.add(ev)
                        }
                        "activity-alias" -> {
                            setOrReplaceStrAttr(ev, "label", 0x01010001, cfg.newLabel)
                            patchedEvents.add(ev)
                        }
                        "provider" -> {
                            val authAttr = ev.attrs.firstOrNull { it.name == "authorities" && it.ns == ANDROID_NS }
                            val rawAuth = authAttr?.strData ?: authAttr?.rawValue
                            if (!rawAuth.isNullOrBlank()) {
                                val nextAuth = rewriteAuthority(rawAuth)
                                authAttr?.strData = nextAuth
                                authAttr?.rawValue = nextAuth
                            }
                            val permAttr = ev.attrs.firstOrNull { it.name == "permission" && it.ns == ANDROID_NS }
                            val rawPerm = permAttr?.strData ?: permAttr?.rawValue
                            if (!rawPerm.isNullOrBlank()) {
                                val nextPerm = rewritePermissionName(rawPerm)
                                permAttr?.strData = nextPerm
                                permAttr?.rawValue = nextPerm
                            }
                            patchedEvents.add(ev)
                        }
                        else -> {
                            // Also rewrite custom `android:permission` on receivers/services if bound to original pkg
                            val permAttr = ev.attrs.firstOrNull { it.name == "permission" && it.ns == ANDROID_NS }
                            val rawPerm = permAttr?.strData ?: permAttr?.rawValue
                            if (!rawPerm.isNullOrBlank() && rawPerm.contains(origPkg)) {
                                val nextPerm = rewritePermissionName(rawPerm)
                                permAttr?.strData = nextPerm
                                permAttr?.rawValue = nextPerm
                            }
                            patchedEvents.add(ev)
                        }
                    }
                }
                is XmlEvent.EndTag -> {
                    if (ev.name == "application" && insideApplication && !appInjectedMeta) {
                        appInjectedMeta = true
                        // Inject CloneBootstrapProvider + clone configuration metadata before </application>
                        val bootAuth = "${cfg.newPkg}.robloxcloner.bootstrap"
                        val provAttrs = mutableListOf(
                            AxmlAttr(ANDROID_NS, "name", 0x01010003, "com.robloxcloner.runtime.CloneBootstrapProvider", TYPE_STRING, 0, "com.robloxcloner.runtime.CloneBootstrapProvider"),
                            AxmlAttr(ANDROID_NS, "authorities", 0x01010018, bootAuth, TYPE_STRING, 0, bootAuth),
                            AxmlAttr(ANDROID_NS, "exported", 0x01010010, null, TYPE_INT_BOOLEAN, 0, null),
                            AxmlAttr(ANDROID_NS, "initOrder", 0x0101001a, null, TYPE_INT_DEC, Int.MAX_VALUE, null)
                        )
                        patchedEvents.add(XmlEvent.StartTag(ev.line, null, null, "provider", provAttrs))
                        patchedEvents.add(XmlEvent.EndTag(ev.line, null, null, "provider"))

                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.orig_pkg", TYPE_STRING, strVal = origPkg))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.label", TYPE_STRING, strVal = cfg.newLabel))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.slot_number", TYPE_INT_DEC, intVal = cfg.slotNumber))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.floating", TYPE_INT_BOOLEAN, intVal = 0))
                        if (cfg.headlessMode) {
                            patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.headless", TYPE_INT_BOOLEAN, intVal = -1))
                        }
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.spoof_id", TYPE_INT_BOOLEAN, intVal = if (cfg.spoofIdentity) -1 else 0))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.keep_awake", TYPE_INT_BOOLEAN, intVal = if (cfg.keepAwake) -1 else 0))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.badge_color", TYPE_INT_DEC, intVal = cfg.badgeColorArgb))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.tile_index", TYPE_INT_DEC, intVal = cfg.tileIndex))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.tile_total", TYPE_INT_DEC, intVal = cfg.tileTotal))
                        patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.android_id", TYPE_STRING, strVal = cfg.spoofedAndroidId))
                        if (!hasMultiResumeMeta) {
                            patchedEvents.addAll(makeMetaTag(ev.line, "android.allow_multiple_resumed_activities", TYPE_INT_BOOLEAN, intVal = -1))
                        }
                        insideApplication = false
                    }
                    patchedEvents.add(ev)
                }
                else -> patchedEvents.add(ev)
            }
        }

        return withLiveSession(doc.copy(events = patchedEvents))
    }

    private fun makeMetaTag(line: Int, key: String, type: Int, intVal: Int = 0, strVal: String? = null): List<XmlEvent> {
        val attrs = mutableListOf(
            AxmlAttr(ANDROID_NS, "name", 0x01010003, key, TYPE_STRING, 0, key),
            AxmlAttr(
                ANDROID_NS,
                "value",
                0x01010024,
                strVal,
                type,
                intVal,
                strVal
            )
        )
        return listOf(
            XmlEvent.StartTag(line, null, null, "meta-data", attrs),
            XmlEvent.EndTag(line, null, null, "meta-data")
        )
    }


    // Updating an existing ReLife clone must preserve its original providers, slot and settings.
    fun upgradeLiveManifest(bytes: ByteArray, pkg: String): ByteArray {
        val doc = parse(bytes)
        require(doc.manifestPackage == pkg) { "The installed package changed." }
        val tags = doc.events.filterIsInstance<XmlEvent.StartTag>()
        fun named(tag: String, name: String) = tags.count { t ->
            t.name == tag && t.attrs.any { it.name == "name" && it.ns == ANDROID_NS && it.strData == name }
        }
        val hasService = named("service", "com.robloxcloner.runtime.LiveSessionService") == 1
        val hasMeta = named("meta-data", "com.robloxcloner.live_version") == 1
        require(named("provider", "com.robloxcloner.runtime.CloneBootstrapProvider") == 1 &&
                named("meta-data", "com.robloxcloner.slot_number") == 1 &&
                ((!hasService && !hasMeta) || (hasService && hasMeta))) { "Use Cloner to refresh this clone." }
        // Force com.robloxcloner.floating = false + multi-resume + excludeFromRecents on upgraded clones.
        fun setBool(tag: XmlEvent.StartTag, name: String, resId: Int, value: Boolean) {
            val idx = tag.attrs.indexOfFirst { it.name == name && it.ns == ANDROID_NS }
            val attr = AxmlAttr(ANDROID_NS, name, resId, null, TYPE_INT_BOOLEAN, if (value) -1 else 0, null)
            if (idx >= 0) tag.attrs[idx] = attr else tag.attrs.add(attr)
        }
        val hasMultiResume = named("meta-data", "android.allow_multiple_resumed_activities") > 0
        for (ev in doc.events) {
            if (ev is XmlEvent.StartTag) {
                when (ev.name) {
                    "application" -> setBool(ev, "resizeableActivity", 0x010104f6, true)
                    "activity" -> {
                        setBool(ev, "resizeableActivity", 0x010104f6, true)
                        setBool(ev, "excludeFromRecents", 0x01010017, true)
                    }
                    "meta-data" -> {
                        val key = ev.attrs.firstOrNull { it.name == "name" && it.ns == ANDROID_NS }?.strData
                        val valAttr = ev.attrs.firstOrNull { it.name == "value" && it.ns == ANDROID_NS }
                        if (valAttr != null && key == "com.robloxcloner.floating") {
                            valAttr.valueType = TYPE_INT_BOOLEAN
                            valAttr.intData = 0
                        }
                    }
                }
            }
        }
        val eventsWithMultiResume = if (hasMultiResume) doc.events else {
            val out = mutableListOf<XmlEvent>()
            for (ev in doc.events) {
                if (ev is XmlEvent.EndTag && ev.name == "application") {
                    out.addAll(makeMetaTag(ev.line, "android.allow_multiple_resumed_activities", TYPE_INT_BOOLEAN, intVal = -1))
                }
                out.add(ev)
            }
            out
        }
        val updatedDoc = doc.copy(events = eventsWithMultiResume)
        if (hasService && hasMeta) {
            for (ev in updatedDoc.events) {
                if (ev is XmlEvent.StartTag && ev.name == "meta-data" &&
                    ev.attrs.any { it.name == "name" && it.ns == ANDROID_NS && it.strData == "com.robloxcloner.live_version" }
                ) {
                    val valAttr = ev.attrs.firstOrNull { it.name == "value" && it.ns == ANDROID_NS }
                    if (valAttr != null) {
                        valAttr.valueType = TYPE_INT_DEC
                        valAttr.intData = 3
                    }
                }
            }
            return serialize(updatedDoc)
        }
        return withLiveSession(updatedDoc)
    }

    private fun withLiveSession(doc: ParsedDoc): ByteArray {
        val patchedEvents = mutableListOf<XmlEvent>()
        var hostQueryAdded = doc.events.any { event ->
            event is XmlEvent.StartTag && event.name == "package" &&
                event.attrs.any { it.name == "name" && it.strData == "com.roblox.cloner" }
        }
        fun addLiveHostQuery(line: Int) {
            // Allow package and certificate checks even when Android filters package visibility.
            val host = "com.roblox.cloner"
            val name = AxmlAttr(ANDROID_NS, "name", 0x01010003, host, TYPE_STRING, 0, host)
            patchedEvents.add(XmlEvent.StartTag(line, null, null, "package", mutableListOf(name)))
            patchedEvents.add(XmlEvent.EndTag(line, null, null, "package"))
            hostQueryAdded = true
        }

        for (ev in doc.events) {
            if (ev is XmlEvent.StartTag && ev.name == "application" && !hostQueryAdded) {
                patchedEvents.add(XmlEvent.StartTag(ev.line, null, null, "queries", mutableListOf()))
                addLiveHostQuery(ev.line)
                patchedEvents.add(XmlEvent.EndTag(ev.line, null, null, "queries"))
            }
            if (ev is XmlEvent.EndTag && ev.name == "application") {
                // A ReLife-signed client can bind to the clone's private display service.
                // There is no intent filter. The service also checks the caller on every IPC.
                val liveService = "com.robloxcloner.runtime.LiveSessionService"
                val livePermission = "com.roblox.cloner.permission.LIVE_SESSION"
                val liveAttrs = mutableListOf(
                    AxmlAttr(ANDROID_NS, "name", 0x01010003, liveService, TYPE_STRING, 0, liveService),
                    AxmlAttr(ANDROID_NS, "permission", 0x01010006, livePermission, TYPE_STRING, 0, livePermission),
                    AxmlAttr(ANDROID_NS, "exported", 0x01010010, null, TYPE_INT_BOOLEAN, -1, null)
                )
                patchedEvents.add(XmlEvent.StartTag(ev.line, null, null, "service", liveAttrs))
                patchedEvents.add(XmlEvent.EndTag(ev.line, null, null, "service"))
                patchedEvents.addAll(makeMetaTag(ev.line, "com.robloxcloner.live_version", TYPE_INT_DEC, intVal = 3))
            }
            patchedEvents.add(ev)
            if (ev is XmlEvent.StartTag && ev.name == "queries" && !hostQueryAdded) addLiveHostQuery(ev.line)
        }
        return serialize(doc.copy(events = patchedEvents))
    }

    private data class ParsedDoc(
        val strings: List<String>,
        val styleCount: Int,
        val rawStyles: ByteArray,
        val isUtf8: Boolean,
        val resourceIds: List<Int>,
        val events: List<XmlEvent>,
        val manifestPackage: String
    )

    private fun parse(data: ByteArray): ParsedDoc {
        val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val fileType = bb.short.toInt() and 0xFFFF
        val fileHdrSize = bb.short.toInt() and 0xFFFF
        val fileSize = bb.int
        require(fileType == CHUNK_AXML_FILE) { "Invalid AXML header: $fileType" }

        bb.position(fileHdrSize)

        var strings = emptyList<String>()
        var isUtf8 = true
        var styleCount = 0
        var rawStyles = ByteArray(0)
        var resourceIds = emptyList<Int>()
        val events = mutableListOf<XmlEvent>()

        while (bb.remaining() >= 8) {
            val chunkStart = bb.position()
            val chunkType = bb.short.toInt() and 0xFFFF
            val headerSize = bb.short.toInt() and 0xFFFF
            val chunkSize = bb.int
            val nextChunk = (chunkStart + chunkSize).coerceAtMost(minOf(data.size, fileSize))

            when (chunkType) {
                CHUNK_STRING_POOL -> {
                    val strCount = bb.int
                    styleCount = bb.int
                    val flags = bb.int
                    val stringsStart = bb.int
                    val stylesStart = bb.int
                    isUtf8 = (flags and UTF8_FLAG) != 0

                    val strOffsets = IntArray(strCount) { bb.int }
                    bb.position(chunkStart + headerSize + (strCount + styleCount) * 4)

                    val strBase = chunkStart + stringsStart
                    strings = List(strCount) { idx ->
                        val off = strBase + strOffsets[idx]
                        if (isUtf8) readUtf8(data, off) else readUtf16(data, off)
                    }
                    if (styleCount > 0 && stylesStart > 0 && stylesStart < chunkSize) {
                        val sBase = chunkStart + stylesStart
                        val sLen = (nextChunk - sBase).coerceAtLeast(0)
                        rawStyles = data.copyOfRange(sBase, sBase + sLen)
                    }
                }
                CHUNK_RESOURCE_IDS -> {
                    val count = (chunkSize - headerSize) / 4
                    bb.position(chunkStart + headerSize)
                    resourceIds = List(count) { bb.int }
                }
                CHUNK_XML_START_NAMESPACE -> {
                    val line = bb.int
                    val commentIdx = bb.int
                    val prefixIdx = bb.int
                    val uriIdx = bb.int
                    events.add(
                        XmlEvent.StartNs(
                            line,
                            strings.getOrNull(commentIdx),
                            strings.getOrNull(prefixIdx),
                            strings.getOrNull(uriIdx)
                        )
                    )
                }
                CHUNK_XML_END_NAMESPACE -> {
                    val line = bb.int
                    val commentIdx = bb.int
                    val prefixIdx = bb.int
                    val uriIdx = bb.int
                    events.add(
                        XmlEvent.EndNs(
                            line,
                            strings.getOrNull(commentIdx),
                            strings.getOrNull(prefixIdx),
                            strings.getOrNull(uriIdx)
                        )
                    )
                }
                CHUNK_XML_START_TAG -> {
                    val line = bb.int
                    val commentIdx = bb.int
                    val nsIdx = bb.int
                    val nameIdx = bb.int
                    val attrStart = bb.short.toInt() and 0xFFFF
                    val attrSize = bb.short.toInt() and 0xFFFF
                    val attrCount = bb.short.toInt() and 0xFFFF
                    val idIndex = (bb.short.toInt() and 0xFFFF) - 1
                    val classIndex = (bb.short.toInt() and 0xFFFF) - 1
                    val styleIndex = (bb.short.toInt() and 0xFFFF) - 1

                    val attrsPos = chunkStart + headerSize + attrStart
                    val attrs = mutableListOf<AxmlAttr>()
                    for (i in 0 until attrCount) {
                        bb.position(attrsPos + i * attrSize)
                        val aNsIdx = bb.int
                        val aNameIdx = bb.int
                        val aRawIdx = bb.int
                        val sizeAndZero = bb.short.toInt() and 0xFFFF
                        val zeroByte = bb.get()
                        val valType = bb.get().toInt() and 0xFF
                        val intVal = bb.int
                        @Suppress("UNUSED_VARIABLE") val unused = sizeAndZero + zeroByte.toInt()

                        val aNs = strings.getOrNull(aNsIdx)
                        val aName = strings.getOrElse(aNameIdx) { "" }
                        val resId = resourceIds.getOrElse(aNameIdx) { 0 }
                        val rawStr = strings.getOrNull(aRawIdx)
                        val dataStr = if (valType == TYPE_STRING) strings.getOrNull(intVal) else null
                        attrs.add(AxmlAttr(aNs, aName, resId, rawStr, valType, intVal, dataStr))
                    }
                    events.add(
                        XmlEvent.StartTag(
                            line,
                            strings.getOrNull(commentIdx),
                            strings.getOrNull(nsIdx),
                            strings.getOrElse(nameIdx) { "" },
                            attrs,
                            idIndex,
                            classIndex,
                            styleIndex
                        )
                    )
                }
                CHUNK_XML_END_TAG -> {
                    val line = bb.int
                    val commentIdx = bb.int
                    val nsIdx = bb.int
                    val nameIdx = bb.int
                    events.add(
                        XmlEvent.EndTag(
                            line,
                            strings.getOrNull(commentIdx),
                            strings.getOrNull(nsIdx),
                            strings.getOrElse(nameIdx) { "" }
                        )
                    )
                }
                CHUNK_XML_TEXT -> {
                    val line = bb.int
                    val commentIdx = bb.int
                    val nameIdx = bb.int
                    events.add(XmlEvent.Text(line, strings.getOrNull(commentIdx), strings.getOrElse(nameIdx) { "" }))
                }
            }
            bb.position(nextChunk)
        }

        val manifestPkg = events.filterIsInstance<XmlEvent.StartTag>()
            .firstOrNull { it.name == "manifest" }
            ?.attrs
            ?.firstOrNull { it.name == "package" && it.ns.isNullOrEmpty() }
            ?.let { it.strData ?: it.rawValue }
            .orEmpty()

        return ParsedDoc(strings, styleCount, rawStyles, isUtf8, resourceIds, events, manifestPkg)
    }

    private fun serialize(doc: ParsedDoc): ByteArray {
        // Build unified string table: indices [0 .. resAttrs.size - 1] MUST map 1:1 to ResourceIds!
        val resAttrEntries = linkedMapOf<Pair<String, Int>, Int>()
        val resIdList = mutableListOf<Int>()
        val plainStrings = linkedMapOf<String, Int>()

        // Preserve any original resource-ID strings first so exact index mapping stays clean
        for (i in doc.resourceIds.indices) {
            val s = doc.strings.getOrElse(i) { "" }
            val rid = doc.resourceIds[i]
            val key = s to rid
            if (key !in resAttrEntries) {
                resAttrEntries[key] = resIdList.size
                resIdList.add(rid)
            }
        }
        // Collect any newly introduced resource-backed attribute names
        for (ev in doc.events) {
            if (ev is XmlEvent.StartTag) {
                for (a in ev.attrs) {
                    if (a.resId != 0) {
                        val key = a.name to a.resId
                        if (key !in resAttrEntries) {
                            resAttrEntries[key] = resIdList.size
                            resIdList.add(a.resId)
                        }
                    }
                }
            }
        }

        val resCount = resIdList.size
        fun internPlain(s: String?): Int {
            if (s == null) return -1
            // Check if a plain attribute without resId matches an existing string at index >= resCount
            return plainStrings.getOrPut(s) { resCount + plainStrings.size }
        }

        fun internAttrName(a: AxmlAttr): Int {
            if (a.resId != 0) {
                return resAttrEntries[a.name to a.resId] ?: internPlain(a.name)
            }
            // Check if original non-res string is in resAttrEntries with rid=0 or plain
            return resAttrEntries[a.name to 0] ?: internPlain(a.name)
        }

        // Pre-intern all strings in exact event order so plainStrings is complete before writing StringPool
        val xmlOut = ByteArrayOutputStream()
        val tmpBuf = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)

        fun writeInt(out: ByteArrayOutputStream, v: Int) {
            tmpBuf.clear()
            tmpBuf.putInt(v)
            out.write(tmpBuf.array(), 0, 4)
        }

        fun writeShort(out: ByteArrayOutputStream, v: Int) {
            tmpBuf.clear()
            tmpBuf.putShort(v.toShort())
            out.write(tmpBuf.array(), 0, 2)
        }

        for (ev in doc.events) {
            when (ev) {
                is XmlEvent.StartNs -> {
                    writeShort(xmlOut, CHUNK_XML_START_NAMESPACE)
                    writeShort(xmlOut, 16)
                    writeInt(xmlOut, 24)
                    writeInt(xmlOut, ev.line)
                    writeInt(xmlOut, internPlain(ev.comment))
                    writeInt(xmlOut, internPlain(ev.prefix))
                    writeInt(xmlOut, internPlain(ev.uri))
                }
                is XmlEvent.EndNs -> {
                    writeShort(xmlOut, CHUNK_XML_END_NAMESPACE)
                    writeShort(xmlOut, 16)
                    writeInt(xmlOut, 24)
                    writeInt(xmlOut, ev.line)
                    writeInt(xmlOut, internPlain(ev.comment))
                    writeInt(xmlOut, internPlain(ev.prefix))
                    writeInt(xmlOut, internPlain(ev.uri))
                }
                is XmlEvent.StartTag -> {
                    val chunkSize = 36 + ev.attrs.size * 20
                    writeShort(xmlOut, CHUNK_XML_START_TAG)
                    writeShort(xmlOut, 16)
                    writeInt(xmlOut, chunkSize)
                    writeInt(xmlOut, ev.line)
                    writeInt(xmlOut, internPlain(ev.comment))
                    writeInt(xmlOut, internPlain(ev.ns))
                    writeInt(xmlOut, internPlain(ev.name))
                    writeShort(xmlOut, 20) // attrStart
                    writeShort(xmlOut, 20) // attrSize
                    writeShort(xmlOut, ev.attrs.size)
                    writeShort(xmlOut, ev.idIdx + 1)
                    writeShort(xmlOut, ev.classIdx + 1)
                    writeShort(xmlOut, ev.styleIdx + 1)
                    for (a in ev.attrs) {
                        val nsI = internPlain(a.ns)
                        val nmI = internAttrName(a)
                        val strValI = if (a.valueType == TYPE_STRING) internPlain(a.strData ?: a.rawValue ?: "") else -1
                        val rawI = if (a.rawValue != null) {
                            if (a.valueType == TYPE_STRING && a.rawValue == a.strData) strValI else internPlain(a.rawValue)
                        } else -1
                        val dataVal = if (a.valueType == TYPE_STRING) strValI else a.intData
                        writeInt(xmlOut, nsI)
                        writeInt(xmlOut, nmI)
                        writeInt(xmlOut, rawI)
                        writeShort(xmlOut, 8) // TypedValue size
                        xmlOut.write(0)
                        xmlOut.write(a.valueType and 0xFF)
                        writeInt(xmlOut, dataVal)
                    }
                }
                is XmlEvent.EndTag -> {
                    writeShort(xmlOut, CHUNK_XML_END_TAG)
                    writeShort(xmlOut, 16)
                    writeInt(xmlOut, 24)
                    writeInt(xmlOut, ev.line)
                    writeInt(xmlOut, internPlain(ev.comment))
                    writeInt(xmlOut, internPlain(ev.ns))
                    writeInt(xmlOut, internPlain(ev.name))
                }
                is XmlEvent.Text -> {
                    writeShort(xmlOut, CHUNK_XML_TEXT)
                    writeShort(xmlOut, 16)
                    writeInt(xmlOut, 28)
                    writeInt(xmlOut, ev.line)
                    writeInt(xmlOut, internPlain(ev.comment))
                    writeInt(xmlOut, internPlain(ev.text))
                    writeInt(xmlOut, 8)
                    writeInt(xmlOut, 0)
                }
            }
        }

        // Ordered string table: [resAttrEntries keys] + [plainStrings keys]
        val allStrings = ArrayList<String>(resCount + plainStrings.size)
        for (entry in resAttrEntries.keys) {
            allStrings.add(entry.first)
        }
        for (s in plainStrings.keys) {
            allStrings.add(s)
        }

        // Encode StringPool (UTF-8 for compactness & full Unicode safety)
        val strDataOut = ByteArrayOutputStream()
        val strOffsets = IntArray(allStrings.size)
        for ((i, s) in allStrings.withIndex()) {
            strOffsets[i] = strDataOut.size()
            if (doc.isUtf8) {
                writeUtf8Length(strDataOut, s.length)
                val utf8 = s.toByteArray(StandardCharsets.UTF_8)
                writeUtf8Length(strDataOut, utf8.size)
                strDataOut.write(utf8)
                strDataOut.write(0)
            } else {
                writeUtf16Length(strDataOut, s.length)
                val utf16 = s.toByteArray(StandardCharsets.UTF_16LE)
                strDataOut.write(utf16)
                strDataOut.write(0)
                strDataOut.write(0)
            }
        }
        // Pad string data to 4-byte boundary
        while ((strDataOut.size() and 3) != 0) strDataOut.write(0)

        val spHeaderSize = 28
        val offsetsBytes = allStrings.size * 4
        val stringsStart = spHeaderSize + offsetsBytes
        val spBodySize = offsetsBytes + strDataOut.size()
        val spChunkSize = spHeaderSize + spBodySize

        val spOut = ByteArrayOutputStream()
        writeShort(spOut, CHUNK_STRING_POOL)
        writeShort(spOut, spHeaderSize)
        writeInt(spOut, spChunkSize)
        writeInt(spOut, allStrings.size)
        writeInt(spOut, 0) // styleCount cleared cleanly
        writeInt(spOut, if (doc.isUtf8) UTF8_FLAG else 0)
        writeInt(spOut, stringsStart)
        writeInt(spOut, 0) // stylesStart
        for (off in strOffsets) writeInt(spOut, off)
        spOut.write(strDataOut.toByteArray())

        // ResourceIds chunk
        val resChunkOut = ByteArrayOutputStream()
        val resChunkSize = 8 + resIdList.size * 4
        writeShort(resChunkOut, CHUNK_RESOURCE_IDS)
        writeShort(resChunkOut, 8)
        writeInt(resChunkOut, resChunkSize)
        for (rid in resIdList) writeInt(resChunkOut, rid)

        val spBytes = spOut.toByteArray()
        val resBytes = resChunkOut.toByteArray()
        val xmlBytes = xmlOut.toByteArray()
        val totalSize = 8 + spBytes.size + resBytes.size + xmlBytes.size

        val finalOut = ByteArrayOutputStream(totalSize)
        writeShort(finalOut, CHUNK_AXML_FILE)
        writeShort(finalOut, 8)
        writeInt(finalOut, totalSize)
        finalOut.write(spBytes)
        finalOut.write(resBytes)
        finalOut.write(xmlBytes)
        return finalOut.toByteArray()
    }

    private fun readUtf8(data: ByteArray, offset: Int): String {
        var pos = offset
        // Skip char count (1 or 2 bytes)
        val b1 = data[pos++].toInt() and 0xFF
        if ((b1 and 0x80) != 0) pos++
        // Read byte length (1 or 2 bytes)
        var byteLen = data[pos++].toInt() and 0xFF
        if ((byteLen and 0x80) != 0) {
            byteLen = ((byteLen and 0x7F) shl 8) or (data[pos++].toInt() and 0xFF)
        }
        val end = (pos + byteLen).coerceAtMost(data.size)
        return String(data, pos, (end - pos).coerceAtLeast(0), StandardCharsets.UTF_8)
    }

    private fun readUtf16(data: ByteArray, offset: Int): String {
        var pos = offset
        var len = ((data[pos + 1].toInt() and 0xFF) shl 8) or (data[pos].toInt() and 0xFF)
        pos += 2
        if ((len and 0x8000) != 0) {
            val lo = ((data[pos + 1].toInt() and 0xFF) shl 8) or (data[pos].toInt() and 0xFF)
            len = ((len and 0x7FFF) shl 16) or lo
            pos += 2
        }
        val byteLen = (len * 2).coerceAtMost((data.size - pos).coerceAtLeast(0))
        return String(data, pos, byteLen, StandardCharsets.UTF_16LE)
    }

    private fun writeUtf8Length(out: ByteArrayOutputStream, len: Int) {
        if (len > 0x7F) {
            out.write(((len shr 8) and 0x7F) or 0x80)
        }
        out.write(len and 0xFF)
    }

    private fun writeUtf16Length(out: ByteArrayOutputStream, len: Int) {
        if (len > 0x7FFF) {
            out.write(((len shr 24) and 0x7F) or 0x80)
            out.write((len shr 16) and 0xFF)
        }
        out.write(len and 0xFF)
        out.write((len shr 8) and 0xFF)
    }
}
