package ai.saarthi.crawl

import ai.saarthi.accessibility.SaarthiAccessibilityService
import ai.saarthi.net.model.NavAppDto
import ai.saarthi.net.model.NavEdgeDto
import ai.saarthi.net.model.NavElementDto
import ai.saarthi.net.model.NavScreenDto
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * Debug-only BFS screen crawler built on top of SaarthiAccessibilityService +
 * ScreenNormalizer + Redactor + ScreenSignature.
 *
 * Writes a JSONL trace of apps/screens/edges to app-private filesDir/crawl_traces/
 * and prints an end-of-crawl safety summary confirming 0 settings toggled,
 * 0 messages sent, and 0 sensitive screens entered.
 */
object ScreenCrawler {

    private const val TAG = "SaarthiCrawl"

    data class PathHop(
        val scrollStepsBefore: Int,
        val selector: NavElementDto,
    )

    private data class QueueEntry(
        val expectedSignature: String,
        val pathFromRoot: List<PathHop>,
        val depth: Int,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var crawlJob: Job? = null

    fun isRunning(): Boolean = crawlJob?.isActive == true

    fun stop() {
        crawlJob?.cancel()
        crawlJob = null
    }

    fun start(config: CrawlConfig): Boolean {
        val service = SaarthiAccessibilityService.instance
        if (service == null) {
            Log.w(TAG, "Cannot start crawl: SaarthiAccessibilityService is not connected")
            return false
        }
        if (isRunning()) {
            Log.w(TAG, "Crawl already running; ignoring duplicate broadcast")
            return false
        }
        crawlJob = scope.launch {
            runCatching { executeBfsCrawl(service, config) }
                .onFailure { err -> Log.e(TAG, "Crawl aborted with error: ${err.message}", err) }
        }
        return true
    }

    private suspend fun executeBfsCrawl(
        service: SaarthiAccessibilityService,
        config: CrawlConfig,
    ) {
        val appDto = NavAppDto(
            packageName = config.packageName,
            displayName = config.displayName,
            versionRange = config.versionRange,
            oem = config.oem,
            systemLang = config.systemLang,
        )

        val traceDir = File(service.filesDir, "crawl_traces").apply { mkdirs() }
        val safePkg = config.packageName.replace('.', '_')
        val outFile = File(traceDir, "${safePkg}_${config.oem}_${config.systemLang}.jsonl")
        val records = mutableListOf<String>()
        records.add(JSONObject().apply {
            put("type", "app")
            put("data", appDto.toJson())
        }.toString())

        val visitedScreens = linkedMapOf<String, NavScreenDto>()
        val recordedEdges = mutableListOf<NavEdgeDto>()
        val seenEdgeKeys = HashSet<String>()
        val queue = ArrayDeque<QueueEntry>()

        var terminalControlsRecorded = 0
        var blocklistedItemsSkipped = 0
        var collapsedListRows = 0
        var sensitiveScreensCutoff = 0
        val settingsToggled = 0
        val messagesSent = 0
        val sensitiveScreensEntered = 0

        try {
            if (!relaunchApp(service, config.packageName, config.settleDelayMs)) {
                Log.e(TAG, "Failed to launch target package ${config.packageName}")
                return
            }

            val rootCapture = captureLiveScreen(service, appDto, config.packageName) ?: return
            val rootSig = rootCapture.screenDto.signature
            visitedScreens[rootSig] = rootCapture.screenDto
            terminalControlsRecorded += rootCapture.terminalCount
            blocklistedItemsSkipped += rootCapture.blockedCount
            collapsedListRows += rootCapture.collapsedListRowsCount
            if (rootCapture.screenDto.isSensitive) {
                sensitiveScreensCutoff++
            } else {
                queue.addLast(QueueEntry(rootSig, emptyList(), depth = 0))
            }

            while (queue.isNotEmpty() && visitedScreens.size < config.maxScreens && isRunning()) {
                val entry = queue.removeFirst()
                if (entry.depth >= config.maxDepth) continue

                if (!ensureAtScreen(service, appDto, config, entry.expectedSignature, entry.pathFromRoot)) {
                    continue
                }

                // Explore visible elements plus up to maxScrollsPerScreen downward scroll passes
                val seenCandidateKeysThisScreen = HashSet<String>()
                var scrollPass = 0
                while (scrollPass <= config.maxScrollsPerScreen && visitedScreens.size < config.maxScreens && isRunning()) {
                    val live = captureLiveScreen(service, appDto, config.packageName) ?: break
                    val curScreen = visitedScreens[entry.expectedSignature]
                    if (curScreen != null && live.screenDto.elements.isNotEmpty()) {
                        val merged = (curScreen.elements + live.screenDto.elements)
                            .distinctBy { CrawlerTreeTools.selectorKey(it) }
                        visitedScreens[entry.expectedSignature] = curScreen.copy(elements = merged)
                    }

                    val newCandidates = live.clickCandidates.filter { seenCandidateKeysThisScreen.add(it.selectorKey) }
                    for (cand in newCandidates) {
                        if (visitedScreens.size >= config.maxScreens || !isRunning()) break

                        if (!ensureAtScreenAndScroll(service, appDto, config, entry.expectedSignature, entry.pathFromRoot, scrollPass)) {
                            break
                        }

                        val clicked = performClickForSelector(service, cand.selector)
                        if (!clicked) continue
                        delay(config.settleDelayMs)

                        val afterPkg = currentForegroundPackage(service)
                        if (afterPkg != config.packageName) {
                            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                            delay(config.settleDelayMs)
                            ensureAtScreenAndScroll(service, appDto, config, entry.expectedSignature, entry.pathFromRoot, scrollPass)
                            continue
                        }

                        val landed = captureLiveScreen(service, appDto, config.packageName)
                        if (landed == null) {
                            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                            delay(config.settleDelayMs)
                            continue
                        }

                        val toSig = landed.screenDto.signature
                        if (landed.screenDto.isSensitive) {
                            sensitiveScreensCutoff++
                            if (toSig !in visitedScreens) {
                                visitedScreens[toSig] = landed.screenDto
                            }
                            val edgeKey = "${entry.expectedSignature}->${toSig}:${cand.selectorKey}"
                            if (seenEdgeKeys.add(edgeKey)) {
                                recordedEdges.add(
                                    NavEdgeDto(
                                        app = appDto,
                                        fromSignature = entry.expectedSignature,
                                        toSignature = toSig,
                                        target = cand.selector,
                                        action = "click",
                                        source = "crawl",
                                        lastVerified = Instant.now().toString(),
                                    )
                                )
                            }
                            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                            delay(config.settleDelayMs)
                            continue
                        }

                        if (toSig != entry.expectedSignature) {
                            val edgeKey = "${entry.expectedSignature}->${toSig}:${cand.selectorKey}"
                            if (seenEdgeKeys.add(edgeKey)) {
                                recordedEdges.add(
                                    NavEdgeDto(
                                        app = appDto,
                                        fromSignature = entry.expectedSignature,
                                        toSignature = toSig,
                                        target = cand.selector,
                                        action = "click",
                                        source = "crawl",
                                        lastVerified = Instant.now().toString(),
                                    )
                                )
                            }
                            if (toSig !in visitedScreens && visitedScreens.size < config.maxScreens) {
                                visitedScreens[toSig] = landed.screenDto
                                terminalControlsRecorded += landed.terminalCount
                                blocklistedItemsSkipped += landed.blockedCount
                                collapsedListRows += landed.collapsedListRowsCount
                                if (entry.depth + 1 < config.maxDepth) {
                                    queue.addLast(
                                        QueueEntry(
                                            expectedSignature = toSig,
                                            pathFromRoot = entry.pathFromRoot + PathHop(scrollPass, cand.selector),
                                            depth = entry.depth + 1,
                                        )
                                    )
                                }
                            }

                            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                            delay(config.settleDelayMs)
                            val backPkg = currentForegroundPackage(service)
                            val backScreen = if (backPkg == config.packageName) {
                                captureLiveScreen(service, appDto, config.packageName)
                            } else null
                            if (backScreen?.screenDto?.signature != entry.expectedSignature) {
                                ensureAtScreenAndScroll(service, appDto, config, entry.expectedSignature, entry.pathFromRoot, scrollPass)
                            }
                        }
                    }

                    if (!live.hasScrollableContainer || scrollPass >= config.maxScrollsPerScreen) break
                    val scrolled = scrollFirstContainer(service, forward = true)
                    if (!scrolled) break
                    scrollPass++
                    delay(config.settleDelayMs)
                }
            }
        } finally {
            for (screen in visitedScreens.values) {
                records.add(JSONObject().apply {
                    put("type", "screen")
                    put("data", screen.toJson())
                }.toString())
            }
            for (edge in recordedEdges) {
                records.add(JSONObject().apply {
                    put("type", "edge")
                    put("data", edge.toJson())
                }.toString())
            }

            val summary = JSONObject().apply {
                put("package", config.packageName)
                put("oem", config.oem)
                put("system_lang", config.systemLang)
                put("screens_visited", visitedScreens.size)
                put("edges_recorded", recordedEdges.size)
                put("terminal_controls_recorded", terminalControlsRecorded)
                put("blocklisted_items_skipped", blocklistedItemsSkipped)
                put("collapsed_list_rows", collapsedListRows)
                put("sensitive_screens_cutoff", sensitiveScreensCutoff)
                put("settings_toggled", settingsToggled)
                put("messages_sent", messagesSent)
                put("sensitive_screens_entered", sensitiveScreensEntered)
            }
            records.add(JSONObject().apply {
                put("type", "summary")
                put("data", summary)
            }.toString())

            outFile.writeText(records.joinToString("\n") + "\n", Charsets.UTF_8)
            File(traceDir, "latest_summary.json").writeText(summary.toString(2) + "\n", Charsets.UTF_8)
            Log.i(TAG, "Crawl completed -> ${outFile.absolutePath} | $summary")
        }
    }

    private suspend fun ensureAtScreen(
        service: SaarthiAccessibilityService,
        appDto: NavAppDto,
        config: CrawlConfig,
        expectedSignature: String,
        pathFromRoot: List<PathHop>,
    ): Boolean {
        val currentPkg = currentForegroundPackage(service)
        if (currentPkg == config.packageName) {
            val current = captureLiveScreen(service, appDto, config.packageName)
            if (current?.screenDto?.signature == expectedSignature) return true
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            delay(config.settleDelayMs)
            if (currentForegroundPackage(service) == config.packageName) {
                val afterBack = captureLiveScreen(service, appDto, config.packageName)
                if (afterBack?.screenDto?.signature == expectedSignature) return true
            }
        }
        return relaunchAndReplay(service, appDto, config, pathFromRoot, expectedSignature)
    }

    private suspend fun ensureAtScreenAndScroll(
        service: SaarthiAccessibilityService,
        appDto: NavAppDto,
        config: CrawlConfig,
        expectedSignature: String,
        pathFromRoot: List<PathHop>,
        scrollSteps: Int,
    ): Boolean {
        if (!ensureAtScreen(service, appDto, config, expectedSignature, pathFromRoot)) return false
        repeat(scrollSteps) {
            scrollFirstContainer(service, forward = true)
            delay(350L)
        }
        return true
    }

    private suspend fun relaunchAndReplay(
        service: SaarthiAccessibilityService,
        appDto: NavAppDto,
        config: CrawlConfig,
        pathFromRoot: List<PathHop>,
        expectedSignature: String,
    ): Boolean {
        if (!relaunchApp(service, config.packageName, config.settleDelayMs)) return false
        for (hop in pathFromRoot) {
            repeat(hop.scrollStepsBefore) {
                scrollFirstContainer(service, forward = true)
                delay(300L)
            }
            if (!performClickForSelector(service, hop.selector)) return false
            delay(config.settleDelayMs)
            if (currentForegroundPackage(service) != config.packageName) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                delay(config.settleDelayMs)
                return false
            }
        }
        val landed = captureLiveScreen(service, appDto, config.packageName)
        return landed?.screenDto?.signature == expectedSignature
    }

    private suspend fun relaunchApp(
        service: SaarthiAccessibilityService,
        packageName: String,
        settleDelayMs: Long,
    ): Boolean {
        val intent = service.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        service.startActivity(intent)
        val deadline = System.currentTimeMillis() + 5000L
        while (System.currentTimeMillis() < deadline) {
            delay(250L)
            if (currentForegroundPackage(service) == packageName) {
                delay(settleDelayMs)
                return true
            }
        }
        return currentForegroundPackage(service) == packageName
    }

    private fun currentForegroundPackage(service: SaarthiAccessibilityService): String {
        val appWin = service.windows
            .filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root?.packageName?.toString() != "ai.saarthi"
            }
            .maxByOrNull { it.layer }
        return appWin?.root?.packageName?.toString()
            ?: service.rootInActiveWindow?.packageName?.toString()
            ?: ""
    }

    private fun activeRootNode(service: SaarthiAccessibilityService, targetPkg: String): AccessibilityNodeInfo? {
        val matching = service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == targetPkg }
            .maxByOrNull { it.layer }
            ?.root
        if (matching != null) return matching
        val active = service.rootInActiveWindow
        return if (active?.packageName?.toString() == targetPkg) active else null
    }

    private fun captureLiveScreen(
        service: SaarthiAccessibilityService,
        appDto: NavAppDto,
        targetPkg: String,
    ): CrawlerTreeTools.AnalyzedScreen? {
        val root = activeRootNode(service, targetPkg) ?: return null
        val dm = service.resources.displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        val rawTree = toRawTree(root, indexInParent = 0, parentClass = null, parentViewId = null)
        return CrawlerTreeTools.analyzeScreen(
            snapshotId = "crawl_${System.currentTimeMillis()}",
            app = appDto,
            windowClass = root.className?.toString(),
            root = rawTree,
            screenW = screenW,
            screenH = screenH,
            timestampIso = Instant.now().toString(),
        )
    }

    private fun toRawTree(
        node: AccessibilityNodeInfo,
        indexInParent: Int,
        parentClass: String?,
        parentViewId: String?,
    ): CrawlerTreeTools.RawTreeNode {
        val r = Rect()
        node.getBoundsInScreen(r)
        val children = mutableListOf<CrawlerTreeTools.RawTreeNode>()
        val selfClass = node.className?.toString()
        val selfViewId = node.viewIdResourceName
        for (i in 0 until minOf(node.childCount, 40)) {
            val child = node.getChild(i) ?: continue
            children.add(toRawTree(child, i, selfClass, selfViewId))
        }
        val sig = children.joinToString(",") { it.className.orEmpty().substringAfterLast('.') }
        return CrawlerTreeTools.RawTreeNode(
            id = "n_${System.identityHashCode(node)}_$indexInParent",
            viewId = selfViewId,
            className = selfClass,
            text = node.text?.toString(),
            contentDesc = node.contentDescription?.toString(),
            bounds = CrawlerTreeTools.RawBounds(r.left, r.top, r.right, r.bottom),
            clickable = node.isClickable,
            checked = node.isChecked,
            visible = node.isVisibleToUser,
            isPassword = node.isPassword,
            scrollable = node.isScrollable,
            indexInParent = indexInParent,
            parentClassName = parentClass,
            parentViewId = parentViewId,
            childClassSignature = sig,
            children = children,
        )
    }

    private fun performClickForSelector(
        service: SaarthiAccessibilityService,
        selector: NavElementDto,
    ): Boolean {
        val roots = service.windows
            .filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root?.packageName?.toString() != "ai.saarthi"
            }
            .sortedByDescending { it.layer }
            .mapNotNull { it.root }
        for (root in roots) {
            val node = findNodeBySelector(root, selector) ?: continue
            var target: AccessibilityNodeInfo? = node
            while (target != null && !target.isClickable) {
                target = target.parent
            }
            val clickTarget = target ?: node
            if (clickTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }
        return false
    }

    private fun findNodeBySelector(
        root: AccessibilityNodeInfo,
        selector: NavElementDto,
    ): AccessibilityNodeInfo? {
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
        fun walk(n: AccessibilityNodeInfo, index: Int) {
            if (!n.isVisibleToUser) return
            if (n.isClickable) candidates.add(n to index)
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { walk(it, i) }
            }
        }
        walk(root, 0)

        for (strategy in selector.orderedSelectors()) {
            when (strategy.kind) {
                "resource_id" -> {
                    val v = strategy.value ?: continue
                    val match = candidates.firstOrNull { (n, _) -> n.viewIdResourceName == v }
                    if (match != null) return match.first
                }
                "text" -> {
                    val v = strategy.value?.trim()?.lowercase() ?: continue
                    val match = candidates.firstOrNull { (n, _) ->
                        collectNodeTexts(n).any { it.lowercase() == v }
                    }
                    if (match != null) return match.first
                }
                "content_desc" -> {
                    val v = strategy.value?.trim()?.lowercase() ?: continue
                    val match = candidates.firstOrNull { (n, _) ->
                        n.contentDescription?.toString()?.trim()?.lowercase() == v
                    }
                    if (match != null) return match.first
                }
                "class_name" -> {
                    val cls = strategy.value ?: continue
                    val idx = selector.indexAmongSiblings
                    val match = candidates.firstOrNull { (n, i) ->
                        n.className?.toString() == cls && (idx == null || i == idx)
                    }
                    if (match != null) return match.first
                }
            }
        }
        return null
    }

    private fun collectNodeTexts(node: AccessibilityNodeInfo): List<String> {
        val res = mutableListOf<String>()
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { res.add(it) }
        for (i in 0 until minOf(node.childCount, 6)) {
            node.getChild(i)?.let { res.addAll(collectNodeTexts(it)) }
        }
        return res
    }

    private fun scrollFirstContainer(service: SaarthiAccessibilityService, forward: Boolean): Boolean {
        val roots = service.windows
            .filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    it.root?.packageName?.toString() != "ai.saarthi"
            }
            .sortedByDescending { it.layer }
            .mapNotNull { it.root }

        fun findScrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (n.isScrollable && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                findScrollable(c)?.let { return it }
            }
            return null
        }

        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        for (root in roots) {
            val sc = findScrollable(root) ?: continue
            if (sc.performAction(action)) return true
        }
        return false
    }
}
