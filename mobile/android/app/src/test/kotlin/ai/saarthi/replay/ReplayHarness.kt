package ai.saarthi.replay

import ai.saarthi.accessibility.SettleDetector
import ai.saarthi.net.model.StepAction
import ai.saarthi.net.model.WindowKind
import ai.saarthi.resolve.BackNavigation
import ai.saarthi.resolve.ClickAttributor
import ai.saarthi.resolve.GuidanceStepNavigator
import ai.saarthi.resolve.LocalNavGraph
import ai.saarthi.resolve.PathVerifier
import ai.saarthi.resolve.PostContext
import ai.saarthi.resolve.PostSpec
import ai.saarthi.resolve.PostconditionEvaluator
import ai.saarthi.resolve.RecipeAdapter
import ai.saarthi.screen.ScreenSnapshot
import ai.saarthi.screen.SignatureScorer
import ai.saarthi.screen.SnapNode
import ai.saarthi.screen.SnapWindow
import ai.saarthi.session.GuidanceSessionController
import ai.saarthi.session.GuidanceSessionController.Effect
import ai.saarthi.session.GuidanceSessionController.Msg
import java.io.File
import org.json.JSONObject

/** Fixture builders for on-device [ScreenSnapshot]s used by unit and replay tests. */
object Fx {
    private var seq = 0L
    private val FULL = listOf(0f, 0f, 1f, 1f)

    fun node(
        id: String,
        text: String? = null,
        desc: String? = null,
        rid: String? = null,
        cls: String = "android.widget.TextView",
        role: String? = null,
        b: List<Float> = listOf(0.05f, 0.30f, 0.95f, 0.36f),
        clickable: Boolean = false,
        checked: Boolean? = null,
        enabled: Boolean = true,
        title: Boolean = false,
        loading: Boolean = false,
        scrollable: Boolean = false,
        parentId: String? = null,
        ancestorId: String? = null,
        kind: WindowKind = WindowKind.APPLICATION,
        canFwd: Boolean = false,
        canBack: Boolean = false,
        visible: Boolean = true,
        password: Boolean = false,
    ) = SnapNode(
        id = id,
        resourceId = rid,
        className = cls,
        role = role ?: ai.saarthi.screen.SnapshotBuilder.roleFor(cls),
        text = text,
        desc = desc,
        boundsNorm = b,
        clickable = clickable,
        enabled = enabled,
        checked = checked,
        scrollable = scrollable,
        visible = visible,
        parentId = parentId,
        clickableAncestorId = ancestorId,
        canScrollForward = canFwd,
        canScrollBackward = canBack,
        isPassword = password,
        isTitle = title,
        isLoadingIndicator = loading,
        windowKind = kind,
    )

    fun title(text: String, rid: String = "com.app:id/toolbar_title") =
        node("t_${text.hashCode()}", text = text, rid = rid, b = listOf(0.15f, 0.04f, 0.7f, 0.09f), title = true)

    fun row(id: String, text: String, rid: String = "android:id/title", y: Float = 0.3f) =
        node(id, text = text, rid = rid, clickable = true, cls = "android.widget.LinearLayout", role = "link_or_row",
            b = listOf(0.0f, y, 1.0f, y + 0.07f))

    fun screen(
        pkg: String,
        vararg nodes: SnapNode,
        top: WindowKind = WindowKind.APPLICATION,
        activity: String? = null,
        ime: Boolean = false,
        topPkg: String = pkg,
    ): ScreenSnapshot {
        val windows = buildList {
            add(SnapWindow(WindowKind.APPLICATION, pkg, 1, FULL))
            if (top != WindowKind.APPLICATION) add(SnapWindow(top, topPkg, 2, listOf(0.5f, 0.05f, 0.98f, 0.5f)))
            if (ime) add(SnapWindow(WindowKind.SYSTEM, "com.google.android.inputmethod.latin", 3, listOf(0f, 0.6f, 1f, 1f), isIme = true))
        }
        return ScreenSnapshot(
            snapshotId = ++seq,
            packageName = if (top != WindowKind.APPLICATION) topPkg else pkg,
            windows = windows,
            activityClass = activity,
            nodes = nodes.toList(),
            imeVisible = ime,
        )
    }
}

/** Loads the three migrated backend recipes as navigator steps (shared by replay tests). */
object Recipes {
    data class Loaded(
        val steps: List<GuidanceStepNavigator.StepSpec>,
        val goalPost: PostSpec?,
        val appPackage: String,
    )

    const val WHATSAPP_FONT = "whatsapp/font_size_v2.json"
    const val DISPLAY_FONT = "settings/display_font_size_v1.json"
    const val WIFI = "settings/wifi_enable_v1.json"
    val ALL = listOf(WHATSAPP_FONT, DISPLAY_FONT, WIFI)

    fun load(relative: String, lang: String = "en"): Loaded {
        val dir = listOf("../../../backend/app/recipes", "../../backend/app/recipes", "backend/app/recipes")
            .map(::File).first { File(it, relative).exists() }
        val obj = JSONObject(File(dir, relative).readText())
        return Loaded(
            steps = RecipeAdapter.parseNavigatorSteps(obj.getJSONArray("steps").toString(), lang),
            goalPost = PostSpec.fromJson(obj.optJSONObject("goal_post")),
            appPackage = obj.getString("app_package"),
        )
    }
}

/**
 * Synthesizes on-device snapshots from a step's `pre` ScreenSpec and target, the way a real
 * screen for that step would look (title, anchors, target control), in en / ta / hi.
 */
object Screens {
    const val PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher"

    fun pick(options: List<String>, lang: String): String? {
        val script = when (lang) {
            "ta" -> Regex("[\\u0B80-\\u0BFF]")
            "hi" -> Regex("[\\u0900-\\u097F]")
            else -> null
        }
        return (script?.let { r -> options.firstOrNull { r.containsMatchIn(it) } }) ?: options.firstOrNull()
    }

    fun forStep(
        loaded: Recipes.Loaded,
        j: Int,
        lang: String = "en",
        extra: List<SnapNode> = emptyList(),
        toggleChecked: Boolean = false,
    ): ScreenSnapshot {
        val step = loaded.steps[j]
        val pre = step.pre
        val rawPkg = pre?.packageName ?: loaded.appPackage
        val pkg = if (rawPkg == SignatureScorer.LAUNCHER_PLACEHOLDER) PIXEL_LAUNCHER else rawPkg
        val kind = pre?.windowKind ?: WindowKind.APPLICATION
        val popupKind = kind == WindowKind.DIALOG || kind == WindowKind.POPUP_MENU || kind == WindowKind.BOTTOM_SHEET
        val winKind = if (popupKind) kind else WindowKind.APPLICATION
        val nodes = ArrayList<SnapNode>()
        pick(pre?.titleAny.orEmpty(), lang)?.let { nodes.add(Fx.title(it).copy(windowKind = winKind)) }
        var y = 0.22f
        pre?.mustHave.orEmpty().forEachIndexed { k, m ->
            if (m.role == "switch") {
                val label = pick(m.textAny, lang) ?: "Switch"
                nodes.add(Fx.node("row_sw", cls = "android.widget.LinearLayout", clickable = true, b = listOf(0f, 0.18f, 1f, 0.26f), kind = winKind))
                nodes.add(Fx.node("lbl_sw", text = label, parentId = "row_sw", ancestorId = "row_sw", b = listOf(0.05f, 0.19f, 0.6f, 0.25f), kind = winKind))
                nodes.add(
                    Fx.node("sw", cls = "android.widget.Switch", rid = "android:id/switch_widget", checked = toggleChecked,
                        parentId = "row_sw", ancestorId = "row_sw", b = listOf(0.8f, 0.19f, 0.95f, 0.25f), kind = winKind),
                )
                return@forEachIndexed
            }
            nodes.add(
                Fx.node("mh$k", text = pick(m.textAny, lang), desc = pick(m.descAny, lang), rid = m.resourceId,
                    cls = m.classAny.firstOrNull() ?: "android.widget.TextView",
                    clickable = true, b = listOf(0.05f, y, 0.95f, y + 0.06f), kind = winKind, role = m.role),
            )
            y += 0.08f
        }
        val labels = step.target?.labels.orEmpty().ifEmpty { step.labels }
        val hasTarget = nodes.any { n -> SignatureScorer.labelMatches(labels, listOfNotNull(n.text, n.desc)) }
        if (!hasTarget && labels.isNotEmpty() && step.action != StepAction.TOGGLE) {
            val topRight = step.regionHint == "top_right"
            val b = if (topRight) listOf(0.88f, 0.04f, 0.98f, 0.10f) else listOf(0.05f, y, 0.95f, y + 0.06f)
            val label = pick(labels, lang)
            nodes.add(
                Fx.node("tgt", text = if (topRight) null else label, desc = if (topRight) label else null,
                    rid = step.target?.resourceId, cls = if (topRight) "android.widget.ImageView" else "android.widget.TextView",
                    clickable = true, b = b, kind = winKind),
            )
        }
        // Arriving on this screen proves the previous step's postcondition.
        val prevPost = loaded.steps.getOrNull(j - 1)?.expectedAfter
        if (prevPost is PostconditionEvaluator.Postcondition.AnyOfLabels &&
            nodes.none { n -> prevPost.anyOfLabels.any { it.equals(n.text, true) || it.equals(n.desc, true) } }
        ) {
            nodes.add(Fx.node("prevpost", text = prevPost.anyOfLabels.first(), b = listOf(0.05f, 0.85f, 0.95f, 0.9f), kind = winKind))
        }
        nodes.addAll(extra)
        return Fx.screen(pkg, *nodes.toTypedArray(), top = winKind)
    }
}

/** Deterministic clock + event timeline that drives SettleDetector and the controller like the service does. */
class ReplayRunner(
    val loaded: Recipes.Loaded,
    startIndex: Int = 0,
    navGraph: LocalNavGraph? = null,
    navMode: BackNavigation.NavMode = BackNavigation.NavMode.GESTURE,
) {
    var now = 1_000L
        private set
    private val settle = SettleDetector()
    val controller = GuidanceSessionController(
        initialSteps = loaded.steps,
        goalPost = loaded.goalPost,
        planPackage = loaded.appPackage,
        navGraph = navGraph,
        navMode = { navMode },
    )
    val effects = ArrayList<Effect>()
    val verdicts = ArrayList<PathVerifier.Verdict>()
    var hideCount = 0
        private set
    private var screen: ScreenSnapshot? = null
    private var click: ClickAttributor.ClickRecord? = null
    private var recheckAt: Long? = null
    var postContext = PostContext()

    init {
        controller.start(startIndex, now)
    }

    val index: Int get() = controller.index

    fun show(snap: ScreenSnapshot, kind: SettleDetector.EventKind = SettleDetector.EventKind.WINDOW_STATE): ReplayRunner {
        screen = snap
        if (settle.onEvent(kind, now).hideHighlight) hideCount++
        controller.onEventActivity(now)
        return this
    }

    fun tap(attribution: ClickAttributor.Attribution): ReplayRunner {
        click = ClickAttributor.ClickRecord(attribution, now, screen?.snapshotId ?: 0L)
        settle.onEvent(SettleDetector.EventKind.CLICK, now)
        controller.onEventActivity(now)
        return this
    }

    fun tapTarget() = tap(ClickAttributor.Attribution.TapTarget)
    fun tapOther(what: String = "Archived") = tap(ClickAttributor.Attribution.TapOther(what))

    /** Advances virtual time, firing settle deadlines and controller rechecks in order. */
    fun advance(ms: Long): ReplayRunner {
        val end = now + ms
        while (true) {
            val due = listOfNotNull(settle.nextDeadline(), recheckAt).filter { it <= end }.minOrNull() ?: break
            now = maxOf(now, due)
            val pendingRecheck = recheckAt
            if (pendingRecheck != null && now >= pendingRecheck) {
                recheckAt = null
                settle.requestEvaluation(now)
                continue
            }
            val snap = screen ?: break
            when (settle.onDeadline(now, snap.isLoading)) {
                is SettleDetector.Candidate.Settled -> {
                    val d = controller.onSettled(snap, click, now, postContext)
                    click = null
                    d.verdict?.let(verdicts::add)
                    effects.addAll(d.effects)
                    recheckAt = d.recheckAtMs
                }
                SettleDetector.Candidate.SlowLoading -> effects.addAll(controller.onLoading(slow = true).effects)
                SettleDetector.Candidate.StillLoading -> effects.addAll(controller.onLoading(slow = false).effects)
                SettleDetector.Candidate.NotDue -> break
            }
        }
        now = end
        return this
    }

    /** Show a screen and let it settle (default: past the quiet period). */
    fun settleOn(snap: ScreenSnapshot, ms: Long = 600L) = show(snap).advance(ms)

    fun idle(ms: Long): List<Effect> {
        now += ms
        return controller.onIdleCheck(now).first.also(effects::addAll)
    }

    fun said(msg: Msg) = effects.any { it is Effect.Say && it.msg == msg }

    val lastVerdict: PathVerifier.Verdict? get() = verdicts.lastOrNull()

    /** User-visible "you are on the wrong screen" outcomes. */
    val wrongVerdictsShown: Int
        get() = effects.count { it is Effect.ShowBack || it is Effect.PauseOffApp || it is Effect.RequestReplan }

    fun clearEffects() = effects.clear()
}
