package app.multisession.browser.ui.tabs

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Parcelable
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import app.multisession.browser.BrowserApp
import app.multisession.browser.R
import app.multisession.browser.session.SessionManager
import app.multisession.browser.tabs.Tab
import app.multisession.browser.tabs.TabGroup
import app.multisession.browser.tabs.TabManager
import app.multisession.browser.tabs.ThumbnailStore
import app.multisession.browser.ui.browser.BrowserActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

/** Name + colour dialog for tab groups. */
object GroupEditDialog {
    fun show(view: View, existing: TabGroup?, onDone: (name: String, color: Int) -> Unit) {
        val ctx = view.context
        val v = LayoutInflater.from(ctx).inflate(R.layout.dialog_group_edit, null)
        val input = v.findViewById<EditText>(R.id.groupNameInput)
        val row = v.findViewById<LinearLayout>(R.id.colorRow)
        input.setText(existing?.name ?: "")
        var selected = existing?.color ?: SessionManager.PALETTE[(0..7).random()]
        val density = ctx.resources.displayMetrics.density
        val size = (36 * density).toInt()
        val swatches = mutableListOf<Pair<Int, View>>()
        fun render() = swatches.forEach { (c, sw) ->
            sw.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); if (c == selected) setStroke((3 * density).toInt(), Color.WHITE) }
        }
        SessionManager.PALETTE.forEach { c ->
            val sw = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = (10 * density).toInt() }; setOnClickListener { selected = c; render() } }
            row.addView(sw); swatches += c to sw
        }
        render()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(if (existing == null) R.string.new_group else R.string.rename_group)
            .setView(v)
            .setPositiveButton(if (existing == null) R.string.create else R.string.save) { _, _ -> onDone(input.text.toString(), selected) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        input.requestFocus()
    }
}

/**
 * Chrome-style tab grid (v2.1.0, reworked v2.3.0-beta-1). Sections: "Pinned" cards, ONE mosaic card per
 * group (2x2 member previews + "+N" + colour dot + name + menu), then "Other tabs". Tapping a group card
 * opens the group detail view (member cards only; back arrow / BACK returns to the grid at its old scroll
 * position). Cards show preview / favicon slot / title / close / active stroke. Long-press drags - the grid
 * stays STATIC while the card moves (v2.1.10), and the release decides everything, Chrome-style: over another
 * tab's card = the two group immediately (unless both pinned, either pinned, or already in the same group -
 * then it is a plain reorder); over a group card = join that group; anywhere else = insert at the nearest
 * card's nearer edge. v2.3.0-beta-2: every target decision follows the dragged card's drawn position
 * (largest-overlap card wins), never the thumb point hidden underneath it. Group cards drag as one row to reorder groups (applyGroupOrder).
 * Pinned cards only move inside the pinned section and normal cards never enter it (reordering can never unpin).
 * The result is committed with TabManager.applyOrder (cards) / applyGroupOrder (group cards) /
 * reorderGroupMembers (inside the group detail view).
 * "Select" enters multi-select mode with a compact bulk action bar. Opening the grid never touches GeckoSessions.
 */
class TabsSheet : BottomSheetDialogFragment(), TabManager.Listener {

    private val core get() = BrowserApp.core()
    private val browser get() = activity as? BrowserActivity
    private lateinit var adapter: Adapter
    private lateinit var recycler: RecyclerView
    private lateinit var subtitle: TextView
    private lateinit var emptyView: TextView
    private lateinit var selectionBar: View
    private lateinit var selectionCount: TextView
    private lateinit var selectButton: ImageButton
    private lateinit var pinButton: TextView
    private lateinit var selectAllButton: TextView
    private val sessionId: String? get() = core.sessions.activeId
    private val selected = LinkedHashSet<String>()
    private var selectionMode = false
    private var spanCount = 2
    /** v2.3.0-beta-2 (Chrome On6.a): current grid cell height in px; recomputed whenever the
     *  recycler width or span count changes, applied to every non-header item at bind time. */
    private var cellHeightPx = 0
    // v2.3.0-beta-1: group detail view - non-null while only one group's members are shown.
    private var groupViewId: String? = null
    private var gridScrollPos: Parcelable? = null
    private lateinit var titleRow: View
    private lateinit var groupBar: View
    private lateinit var groupBack: View
    private lateinit var groupDot: View
    private lateinit var groupName2: TextView
    private lateinit var groupNewTab: View
    private lateinit var groupMore: View

    enum class Section { PINNED, GROUP, OTHER }

    sealed class Row(val key: String) {
        class Header(val section: Section, val group: TabGroup?) : Row("h:" + (group?.id ?: section.name))
        class Card(val tab: Tab) : Row("t:" + tab.id)
        /** v2.3.0-beta-1: one grid cell for a whole group (members live behind the detail view). */
        class GroupCard(val group: TabGroup) : Row("g:" + group.id)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.sheet_tabs, container, false)

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply { state = BottomSheetBehavior.STATE_EXPANDED; skipCollapsed = true }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        subtitle = view.findViewById(R.id.sheetSubtitle)
        emptyView = view.findViewById(R.id.emptyView)
        titleRow = view.findViewById(R.id.titleRow)
        groupBar = view.findViewById(R.id.groupBar)
        groupBack = view.findViewById(R.id.groupBack)
        groupDot = view.findViewById(R.id.groupDot)
        groupName2 = view.findViewById(R.id.groupName2)
        groupNewTab = view.findViewById(R.id.groupNewTab)
        groupMore = view.findViewById(R.id.groupMore)
        selectionBar = view.findViewById(R.id.selectionBar)
        selectionCount = view.findViewById(R.id.selectionCount)
        selectButton = view.findViewById(R.id.selectButton)
        pinButton = view.findViewById(R.id.bulkPin)
        selectAllButton = view.findViewById(R.id.bulkSelectAll)
        adapter = Adapter()
        recycler = view.findViewById(R.id.tabsRecycler)
        spanCount = chromeSpanCount()
        recycler.layoutManager = GridLayoutManager(requireContext(), spanCount).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (adapter.rows.getOrNull(position) is Row.Header) spanCount else 1
            }
        }
        recycler.adapter = adapter
        recycler.setHasFixedSize(false)
        recycler.setItemViewCacheSize(12)
        // v2.3.0-beta-2 (Chrome Wi6.E / On6.a): re-derive span count + cell height whenever the
        // sheet's width changes. The activity handles rotation via configChanges, so this view is
        // NOT recreated on rotate - this listener is the real recompute path.
        recycler.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left == oldRight - oldLeft) return@addOnLayoutChangeListener
            val span = chromeSpanCount()
            if (span != spanCount) {
                spanCount = span
                (recycler.layoutManager as? GridLayoutManager)?.spanCount = span
            }
            recomputeCellHeight()
            adapter.notifyDataSetChanged()
        }
        touchHelper.attachToRecyclerView(recycler)
        // v2.1.7 (issue O) / v2.1.10 (A9): observe the gesture without changing how the events are
        // delivered (always false -> RecyclerView/ItemTouchHelper see every event as before); the
        // listener only refreshes the drop targets (from the card's tracked draw offset) so clearView
        // can decide where the card landed.
        recycler.setOnTouchListener(dragFingerListener)

        view.findViewById<View>(R.id.newTabButton).setOnClickListener { browser?.newTab(); dismiss() }
        view.findViewById<View>(R.id.newGroupButton).setOnClickListener { v ->
            val sid = sessionId ?: return@setOnClickListener
            GroupEditDialog.show(v, null) { name, color -> core.tabs.createGroup(sid, name.ifBlank { getString(R.string.group_default_name) }, color) }
        }
        selectButton.setOnClickListener { setSelectionMode(!selectionMode) }
        view.findViewById<View>(R.id.moreButton).setOnClickListener { showOverflow(it) }

        selectAllButton.setOnClickListener { toggleSelectAll() }
        view.findViewById<View>(R.id.bulkClose).setOnClickListener { closeSelected() }
        view.findViewById<View>(R.id.bulkMove).setOnClickListener { moveSelected(it) }
        view.findViewById<View>(R.id.bulkGroup).setOnClickListener { groupSelected(it) }
        view.findViewById<View>(R.id.bulkUngroup).setOnClickListener { withSelection { core.tabs.setTabsGroup(it, null) } }
        view.findViewById<View>(R.id.bulkArchive).setOnClickListener { archiveSelected() }
        pinButton.setOnClickListener { withSelection { ids -> core.tabs.setPinned(ids, !ids.all { core.tabs.get(it)?.pinned == true }) } }
        view.findViewById<View>(R.id.bulkDone).setOnClickListener { setSelectionMode(false) }

        core.tabs.addListener(this)
        // v2.3.0-beta-1: system BACK exits the group view first; only a plain grid closes the sheet.
        // BOTH key actions must be consumed: letting ACTION_DOWN reach Dialog.dispatchKeyEvent would
        // trigger its isTracking()/cancel() path and dismiss the whole sheet before ACTION_UP runs.
        dialog?.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && groupViewId != null) {
                if (event.action == KeyEvent.ACTION_UP) exitGroupView()
                true
            } else false
        }
        rebuild()
        scrollToCurrent()
        browser?.captureCurrentThumbnail()   // v2.3.0-beta-1: fresh preview for the live tab on open
    }

    override fun onDestroyView() {
        core.tabs.removeListener(this)
        super.onDestroyView()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The activity keeps configChanges for orientation/screenSize, so this fragment survives
        // rotation and gets the callback directly (no onViewCreated re-run).
        if (!::recycler.isInitialized) return
        val span = chromeSpanCount()
        if (span != spanCount) {
            spanCount = span
            (recycler.layoutManager as? GridLayoutManager)?.spanCount = span
        }
        recomputeCellHeight()
        rebuild()
    }

    /** Chrome Wi6.E: screenWidthDp < 600 -> 2 columns, 600-799 -> 3, >= 800 -> 4. */
    private fun chromeSpanCount(): Int = when (resources.configuration.screenWidthDp) {
        in 0..599 -> 2
        in 600..799 -> 3
        else -> 4
    }

    /**
     * Chrome On6.a: cellH = (colW - 24dp) / 0.85 + 60dp, colW = (recycler width - 16dp padding)
     * / spanCount. 0.85 is the card's width/height portrait ratio, 24dp and 60dp are the exact
     * margins + title row + thumbnail insets (see design doc 2026-12-10, section 1).
     */
    private fun recomputeCellHeight() {
        if (!::recycler.isInitialized) return
        val usable = recycler.width - recycler.paddingStart - recycler.paddingEnd
        if (usable <= 0 || spanCount <= 0) return
        val d = resources.displayMetrics.density
        val colW = usable / spanCount
        cellHeightPx = (((colW - 24 * d) / 0.85f) + 60 * d).toInt()
    }

    override fun onTabsChanged(sessionId: String) { if (sessionId == this.sessionId && ::adapter.isInitialized) rebuild() }
    override fun onTabUpdated(tab: Tab) {
        if (tab.sessionId != sessionId || !::adapter.isInitialized) return
        // v2.1.10 (A9): any adapter notification while a drag runs can cancel it mid-gesture
        // (layout detaches the dragged holder -> clearView sees NO_POSITION -> drop lost).
        // Defer both: rebuild() runs it after the drop, this just sets the same flag.
        if (dragHolder != null) { dragPendingRebuild = true; return }
        adapter.refreshTab(tab)
    }

    // ------------------------------------------------------------------ rows

    private fun rebuild() {
        if (dragHolder != null) { dragPendingRebuild = true; return }
        val sid = sessionId ?: return
        val rows = mutableListOf<Row>()
        // v2.3.0-beta-1: group detail view - only the open group's member cards; a deleted group
        // (or a session switch) falls back to the grid.
        val openGroup = groupViewId?.let { core.tabs.group(it) }?.takeIf { it.sessionId == sid }
        if (groupViewId != null && openGroup == null) groupViewId = null
        if (openGroup != null) {
            core.tabs.tabsInGroup(openGroup.id).filter { !it.pinned }.forEach { rows += Row.Card(it) }
            adapter.submit(rows)
            bindGroupBar(openGroup)
            titleRow.isVisible = false
            groupBar.isVisible = true
            emptyView.isVisible = rows.isEmpty()
            if (selectionMode) {
                val visible = rows.filterIsInstance<Row.Card>().map { it.tab.id }.toSet()
                selected.retainAll(visible)
                updateSelectionBar()
            }
            return
        }
        titleRow.isVisible = true
        groupBar.isVisible = false
        val pinned = core.tabs.pinnedTabs(sid)
        val groups = core.tabs.groupsFor(sid)
        if (pinned.isNotEmpty()) { rows += Row.Header(Section.PINNED, null); pinned.forEach { rows += Row.Card(it) } }
        // v2.3.0-beta-1: one mosaic card per group instead of a header + member cards.
        groups.forEach { g -> rows += Row.GroupCard(g) }
        val ungrouped = core.tabs.ungroupedTabs(sid)
        if (groups.isNotEmpty() || pinned.isNotEmpty()) rows += Row.Header(Section.OTHER, null)
        ungrouped.forEach { rows += Row.Card(it) }
        adapter.submit(rows)
        val count = core.tabs.countFor(sid)
        val archived = core.tabs.archivedCountFor(sid)
        var text = (core.sessions.get(sid)?.name ?: "") + " · " + resources.getString(if (count == 1) R.string.tab_count_fmt else R.string.tabs_count_fmt, count)
        if (archived > 0) text += " · " + getString(R.string.archived_count_fmt, archived)
        subtitle.text = text
        emptyView.isVisible = count == 0 && groups.isEmpty()
        if (selectionMode) {
            val visible = adapter.rows.filterIsInstance<Row.Card>().map { it.tab.id }.toSet()
            selected.retainAll(visible)
            updateSelectionBar()
        }
    }

    /** v2.3.0-beta-1: Chrome-style group detail - members only; the grid scroll position waits for BACK. */
    private fun enterGroupView(g: TabGroup) {
        gridScrollPos = (recycler.layoutManager as GridLayoutManager).onSaveInstanceState()
        groupViewId = g.id
        rebuild()
        recycler.scrollToPosition(0)
    }

    /** v2.3.0-beta-1: back to the grid at the position it was left at (falls back to the live tab). */
    private fun exitGroupView() {
        groupViewId = null
        rebuild()
        val pos = gridScrollPos
        gridScrollPos = null
        if (pos != null) (recycler.layoutManager as GridLayoutManager)?.onRestoreInstanceState(pos)
        else scrollToCurrent()
    }

    /** v2.3.0-beta-1: header row of the group detail view. */
    private fun bindGroupBar(g: TabGroup) {
        groupName2.text = g.name
        groupDot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(g.color) }
        groupBack.setOnClickListener { exitGroupView() }
        groupNewTab.setOnClickListener { newTabInGroup(g) }
        groupMore.setOnClickListener { showGroupMenu(it, g) }
    }

    private fun scrollToCurrent() {
        val cur = browser?.currentTabIdOrNull() ?: return
        var i = adapter.rows.indexOfFirst { it is Row.Card && it.tab.id == cur }
        if (i < 0) {
            // v2.3.0-beta-1: a grouped tab has no card in the grid - scroll to its group card.
            val gid = core.tabs.get(cur)?.groupId
            if (gid != null) i = adapter.rows.indexOfFirst { it is Row.GroupCard && it.group.id == gid }
        }
        if (i > 0) recycler.post { (recycler.layoutManager as? GridLayoutManager)?.scrollToPositionWithOffset(i, 0) }
    }

    /** Reads the displayed order back into the model (hidden tabs of collapsed groups keep their group). */
    private fun commitOrder() {
        val sid = sessionId ?: return
        // v2.3.0-beta-1: inside the group view the rows are members only - reorder within the group
        // (the grid's header scan would otherwise see no GROUP header and ungroup every member).
        groupViewId?.let { gid ->
            core.tabs.reorderGroupMembers(gid, adapter.rows.filterIsInstance<Row.Card>().map { it.tab.id })
            return
        }
        val ordered = mutableListOf<Pair<String, String?>>()
        var current: Row.Header? = null
        adapter.rows.forEach { r ->
            when (r) {
                is Row.Header -> current = r
                is Row.GroupCard -> Unit   // v2.3.0-beta-1: group order travels through applyGroupOrder, not here
                is Row.Card -> ordered += r.tab.id to when (current?.section) {
                    Section.GROUP -> current?.group?.id
                    Section.OTHER -> null
                    Section.PINNED -> r.tab.groupId      // pinned cards keep their membership
                    null -> null
                }
            }
        }
        val seen = ordered.map { it.first }.toSet()
        core.tabs.tabsFor(sid).filter { it.id !in seen }.forEach { ordered += it.id to it.groupId }
        core.tabs.applyOrder(sid, ordered)
    }

    private fun sectionAt(list: List<Row>, index: Int): Section {
        for (i in index - 1 downTo 0) (list[i] as? Row.Header)?.let { return it.section }
        return Section.OTHER
    }

    // ------------------------------------------------------------------ drag & drop / swipe (v2.1.7, reworked v2.1.10)

    /** Finger tracking while a drag runs (issue P: ItemTouchHelper reports positions, never "on vs beside"). */
    private var dragHolder: RecyclerView.ViewHolder? = null
    /** The row currently dragged (card or GROUP header), captured at drag start - stable even while positions shift. */
    private var draggedRow: Row? = null
    private var dragTX = 0f
    private var dragTY = 0f
    /** Chrome k.m() `s`: the card ever translated during this drag (any dX/dY at all). */
    private var dragMoved = false
    /** Chrome k.m() `r`: a reorder/group/swipe fired during this drag. */
    private var dragActed = false
    private var groupTargetId: String? = null
    /** v2.3.0-beta-1: the group card the dragged card covers while dragging an ungrouped/foreign card (join target). */
    private var groupTarget: TabGroup? = null
    /** v2.3.0-beta-2 (Chrome l.a state 4): the item whose drop ring is currently revealed. */
    private var ringShown: View? = null
    /** Row key of the ring target - bind() uses it to keep ring/shrink only on the right row. */
    private var ringShownKey: String? = null
    /** A rebuild/tab refresh arrived while a drag ran; consumed right after the drop dispatch. */
    private var dragPendingRebuild = false
    private val swipePaint = Paint().apply { color = 0x33E53935 }   // translucent red behind a swiping card
    /** v2.3.0-beta-2 (Chrome k.n): the 144dp swipe fade gives exactly one haptic per gesture. */
    private var swipeHapticked = false

    /**
     * v2.3.0-beta-2: clears the drop highlight (ring + inner scale). The beta-1/2/3 version also
     * restored the card stroke that setCardTarget used to overwrite - the ring never touches
     * strokes, so there is nothing to restore and no mid-drag notifyItemChanged either.
     */
    private fun clearDropTarget() {
        groupTarget = null
        groupTargetId = null
        // Guard: updateDropTarget calls this on every frame with no target - without the null
        // check the scale-back animation would restart 60 times a second.
        ringShown?.let { r ->
            r.findViewById<View>(R.id.dropRing)?.isVisible = false
            (r.findViewById<View>(R.id.tabCard) ?: r.findViewById<View>(R.id.gcCard))
                ?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(218L)?.start()
        }
        ringShown = null
        ringShownKey = null
    }

    /**
     * Chrome (l.a state 4): reveal the ring behind the target, shrink its inner content to 0.8 (218ms).
     * [key] is the target row's key: a reflow rebinds every visible row, so bind() may have reset
     * the visuals (or the row may have moved to another holder) - the same-view fast path re-asserts
     * instead of silently keeping a ring that is no longer drawn.
     */
    private fun ringTarget(v: View?, key: String?) {
        if (v != null && v === ringShown && ringShownKey == key) {
            val ring = v.findViewById<View>(R.id.dropRing)
            if (ring?.isVisible != true) {
                ring.isVisible = true
                (v.findViewById<View>(R.id.tabCard) ?: v.findViewById<View>(R.id.gcCard))?.let {
                    it.animate().cancel(); it.scaleX = 0.8f; it.scaleY = 0.8f
                }
            }
            return
        }
        clearDropTarget()
        if (v == null) return
        ringShown = v
        ringShownKey = key
        v.findViewById<View>(R.id.dropRing)?.isVisible = true
        (v.findViewById<View>(R.id.tabCard) ?: v.findViewById<View>(R.id.gcCard))
            ?.animate()?.scaleX(0.8f)?.scaleY(0.8f)?.setDuration(218L)?.start()
    }

    /**
     * Chrome k(): first child in layout order whose intersection with the dragged card's drawn
     * rect exceeds 50% of that child's OWN area. Integer maths (`area * 2 > own`) so a card
     * exactly half covered never passes on rounding. dragTX/dragTY are ItemTouchHelper's
     * translation = drawn offset from the CURRENT layout slot, so this stays correct after a
     * live reflow moves the slot (ItemTouchHelper keeps mSelectedStart fixed at select()).
     */
    private fun overlapTarget(dragged: View): View? {
        val d = Rect(
            (dragged.left + dragTX).toInt(), (dragged.top + dragTY).toInt(),
            (dragged.right + dragTX).toInt(), (dragged.bottom + dragTY).toInt()
        )
        for (i in 0 until recycler.childCount) {
            val c = recycler.getChildAt(i) ?: continue
            if (c === dragged) continue
            val r = Rect(c.left, c.top, c.right, c.bottom)
            if (!r.intersect(d)) continue
            val area = r.width().toLong() * r.height()
            val own = c.width.toLong() * c.height
            if (area * 2 > own) return c
        }
        return null
    }

    /**
     * v2.3.0-beta-2 (Chrome k()): 50%-overlap targeting replaces beta-3's centre-point rule -
     * the card the dragged card actually COVERS decides (tab = group-ready, mosaic = join-ready,
     * header/gap/short overlap = no target so the drop keeps the reflowed position).
     * Group ids are assigned AFTER ringTarget returns: ringTarget clears them first (pre-flight
     * ruling in the SDD ledger - assigning before would null the drop).
     */
    private fun updateDropTarget() {
        val draggedVh = dragHolder ?: return
        val src = draggedRow
        if (src == null) { clearDropTarget(); return }
        val hit = overlapTarget(draggedVh.itemView) ?: return clearDropTarget()
        val vh = recycler.getChildViewHolder(hit)
        val pos = vh.bindingAdapterPosition
        // Mid-reflow window: moveRowTo's submit() -> notifyDataSetChanged() flags EVERY holder
        // INVALID, so positions read NO_POSITION until the next layout pass. Keep the target from
        // the previous frame instead of clearing - clearing here would silently drop the group join
        // the instant a reflow under the finger invalidated positions (the reorder already
        // committed in onMove, which is why only the join was ever lost).
        if (pos == RecyclerView.NO_POSITION) return
        val row = adapter.rows.getOrNull(pos) ?: return clearDropTarget()
        when {
            row is Row.Card && src is Row.Card -> {
                val t = row.tab
                val groupable = t.id != src.tab.id && !t.pinned && !src.tab.pinned &&
                    (t.groupId == null || t.groupId != src.tab.groupId)
                if (groupable) { ringTarget(hit, row.key); groupTargetId = t.id } else clearDropTarget()
            }
            row is Row.GroupCard && src is Row.Card && !src.tab.pinned && row.group.id != src.tab.groupId -> {
                ringTarget(hit, row.key)
                groupTarget = row.group
            }
            else -> clearDropTarget()
        }
    }

    /**
     * Records drag events while ItemTouchHelper drags; always returns false, so RecyclerView
     * and ItemTouchHelper see every event exactly as before (they install their own item touch
     * listener - this is a plain OnTouchListener on the RecyclerView). UP/CANCEL deliberately do NOT
     * clear the targets: clearView runs right after this listener and reads them (the old hold-timer
     * cleared them first, which is why grouping never fired on release). v2.3.0-beta-2: no finger
     * coordinates anymore - updateDropTarget reads the dragged card's tracked translation.
     */
    private val dragFingerListener = View.OnTouchListener { _, ev ->
        // Safety net: a fresh gesture can only start after the previous stream ended, so a
        // dragHolder left behind by a silently-cancelled drag is stale - clear it (and any
        // leftover highlight) instead of feeding targets forever.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && dragHolder != null) abortStaleDrag()
        if (dragHolder != null) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> updateDropTarget()
                else -> Unit
            }
        }
        false
    }

    /** Drops stale drag state left by a cancelled drag (visuals, highlight, deferred rebuild). */
    private fun abortStaleDrag() {
        val vh = dragHolder
        dragHolder = null; draggedRow = null
        dragMoved = false; dragActed = false
        vh?.itemView?.let { it.animate().cancel(); it.alpha = 1f; it.scaleX = 1f; it.scaleY = 1f }
        clearDropTarget()
        if (dragPendingRebuild) { dragPendingRebuild = false; rebuild() }
    }

    /**
     * v2.1.10 (A9), Chrome-style: dropping a tab onto another tab's card groups the two immediately
     * (no more 600 ms hold). The target's group wins (the dragged tab joins it); otherwise the
     * dragged tab's group is reused; only then is a new group created (same default name/colour as
     * the group dialog). Pinned tabs never group (checked at the highlight already) and same-group
     * drops fall through to a plain reorder.
     */
    private fun groupByDrag(draggedId: String, targetId: String) {
        val sid = sessionId ?: return
        val dragged = core.tabs.get(draggedId) ?: return
        val target = core.tabs.get(targetId) ?: return
        if (dragged.id == target.id) return
        val gid = target.groupId ?: dragged.groupId
            ?: core.tabs.createGroup(sid, getString(R.string.group_default_name), 0xFF2962FF.toInt()).id
        core.tabs.setTabsGroup(listOf(draggedId, targetId), gid)
        rebuild()
        browser?.snack(getString(R.string.group_created))
    }

    /**
     * Inserts the card [draggedId] so it lands before row [beforeIndex] (original list coordinates;
     * rows.size = append). Section rules of the old live-reorder are preserved: a card may never
     * enter the pinned section it does not belong to, and never above the first header. Committed
     * with TabManager.applyOrder through commitOrder(); returns false when nothing moved.
     */
    private fun moveRowTo(draggedId: String, beforeIndex: Int): Boolean {
        val from = adapter.rows.indexOfFirst { it is Row.Card && it.tab.id == draggedId }
        if (from == -1) return false
        val to = beforeIndex.coerceIn(0, adapter.rows.size)
        val card = adapter.rows[from] as Row.Card
        val copy = adapter.rows.toMutableList()
        copy.removeAt(from)
        val adj = (if (to > from) to - 1 else to).coerceIn(0, copy.size)
        if (adj == from) return false                     // would land exactly where it already is
        val targetSection = sectionAt(copy, adj)
        if (targetSection == Section.GROUP) return false   // v2.3.0-beta-1: cards never land positionally among group cards (join = drop target)
        if ((targetSection == Section.PINNED) != card.tab.pinned) return false   // pinned stays pinned, normal stays normal
        if (adj == 0 && copy.isNotEmpty() && copy[0] is Row.Header) return false  // nothing above the first header
        copy.add(adj, card)
        adapter.submit(copy)
        commitOrder()
        return true
    }

    /**
     * v2.3.0-beta-2 (Chrome): live reflow for a GROUP card - it swaps one step with the group card
     * at [insertAt] (same stepwise maths as moveRowTo: insert-before semantics, rows.size = append)
     * and persists with TabManager.applyGroupOrder. Replaces beta-1's dropGroupCard() nearest-card
     * guessing: the drop now simply keeps wherever the model already moved to during the drag.
     * The caller (onMove) decides the side - the Row.GroupCard target-type check lives there,
     * keyed on the true target position, because [insertAt] may be one past it.
     */
    private fun moveGroupRowTo(groupId: String, insertAt: Int): Boolean {
        val sid = sessionId ?: return false
        if (insertAt !in 0..adapter.rows.size) return false
        val from = adapter.rows.indexOfFirst { it is Row.GroupCard && it.group.id == groupId }
        if (from == -1) return false
        val copy = adapter.rows.toMutableList()
        val item = copy.removeAt(from)
        val adj = (if (insertAt > from) insertAt - 1 else insertAt).coerceIn(0, copy.size)
        if (adj == from) return false   // would land exactly where it already is (was: returned true -> dead drag)
        copy.add(adj, item)
        adapter.submit(copy)
        core.tabs.applyGroupOrder(sid, copy.filterIsInstance<Row.GroupCard>().map { it.group.id })
        return true
    }

    private val touchHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
            if (selectionMode) return 0
            // v2.3.0-beta-1: group cards reorder (no swipe); plain headers are fixed anchors.
            if (vh is GroupCardVH) return makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
            if (vh is HeaderVH) return 0
            if (vh !is CardVH) return 0
            val card = adapter.rows.getOrNull(vh.bindingAdapterPosition) as? Row.Card
            // v2.1.7 (issue O): swipe-to-close, but never for a pinned tab - those must not vanish by accident.
            val swipe = if (card?.tab?.pinned == true) 0 else ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
            return makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, swipe)
        }
        override fun isLongPressDragEnabled() = !selectionMode
        override fun isItemViewSwipeEnabled() = !selectionMode
        // v2.3.0-beta-2 (Chrome): LIVE REFLOW - onMove mutates the model, neighbours shift under
        // the finger, and clearView has no reorder left to dispatch. commitOrder() runs INSIDE
        // moveRowTo (no second persist here). A refused move (pinned boundary, section rule, own
        // slot) returns false and ItemTouchHelper stops swapping for that target - no jitter: its
        // 50%-of-slot move threshold resets as soon as the layout slot catches up to the finger.
        // commitOrder -> onTabsChanged -> rebuild() is safe because rebuild() defers to
        // dragPendingRebuild while dragHolder != null (see rebuild()).
        override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            val dragged = draggedRow ?: return false
            val targetPos = to.bindingAdapterPosition
            if (targetPos == RecyclerView.NO_POSITION) return false
            val dragIdx = adapter.rows.indexOfFirst { it.key == dragged.key }
            if (dragIdx == -1) return false
            // v2.3.0-beta-2 bugfix (user report): ItemTouchHelper offers the CROSSED card as the
            // target and moveRowTo/moveGroupRowTo insert BEFORE the given index - so dragging the
            // left card to the RIGHT of its immediate right neighbour resolved to
            // insert-at-(from+1), which is a no-op (adj == from) and the neighbour never slid.
            // Pick the side from the DRAWN card's centre (dragTX/dragTY track the drawn offset,
            // updated in onChildDraw) against the target's cell: centre above the target's row ->
            // before; at/below its row and into its cell -> take the target's slot (insert after);
            // a target earlier in reading order always stays insert-before (that direction
            // already reflows correctly).
            val tv = to.itemView
            val dcx = from.itemView.left + dragTX + from.itemView.width / 2f
            val dcy = from.itemView.top + dragTY + from.itemView.height / 2f
            val insertAt = when {
                targetPos <= dragIdx -> targetPos
                dcy < tv.top -> targetPos
                dcy > tv.bottom -> targetPos + 1
                dcx >= tv.left -> targetPos + 1
                else -> targetPos
            }
            val ok = when (dragged) {
                is Row.Card -> {
                    // Cards never reflow into the group-card block or above a header: those swap
                    // targets are not Row.Card, so the join ring (group cards) or moveRowTo's
                    // section rules (pinned/headers) handle them instead. This is the real
                    // enforcement of "no landing in the group-card region" - sectionAt() can never
                    // return Section.GROUP because rebuild() emits no GROUP header (the guard in
                    // moveRowTo is dead code), and ItemTouchHelper does not filter drop targets by
                    // movement flags, so without this check a card could wedge between mosaics
                    // mid-drag and snap back at the next rebuild (drop looks like a no-op).
                    if (adapter.rows.getOrNull(targetPos) !is Row.Card) false
                    else moveRowTo(dragged.tab.id, insertAt)
                }
                is Row.GroupCard ->
                    // Same target-type rule, keyed on the TRUE target position (insertAt may be
                    // one past it - e.g. after the last group card, before the OTHER header).
                    if (adapter.rows.getOrNull(targetPos) !is Row.GroupCard) false
                    else moveGroupRowTo(dragged.group.id, insertAt)
                else -> false
            }
            if (ok) dragActed = true
            return ok
        }
        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
            val card = adapter.rows.getOrNull(vh.bindingAdapterPosition) as? Row.Card
            dragActed = true   // Chrome k.m() `r`: a swipe is an action, never a tap
            clearDropTarget(); dragHolder = null; draggedRow = null
            // v2.1.7 (issue O): a swipe closes the tab immediately and offers Undo - no dialog, the
            // gesture itself is the confirmation (Chrome/Firefox Android behave the same).
            if (card != null) {
                val b = browser
                if (b != null) b.closeTab(card.tab, undo = true) else core.tabs.closeTab(card.tab.id)
            }
            rebuild()
        }
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            vh.itemView.animate().cancel()
            vh.itemView.alpha = 1f; vh.itemView.scaleX = 1f; vh.itemView.scaleY = 1f
            val active = dragHolder ?: return   // swipe recovery / idle clear: no drop to dispatch
            if (vh !== active) {
                // Another row's recovery while our drag runs (or the dragged holder was recreated):
                // always un-stick the holder we styled; only proceed for the dragged row itself.
                active.itemView.animate().cancel()
                active.itemView.alpha = 1f; active.itemView.scaleX = 1f; active.itemView.scaleY = 1f
                val rp = vh.bindingAdapterPosition
                val rrow = if (rp == RecyclerView.NO_POSITION) null else adapter.rows.getOrNull(rp)
                if (rrow?.key != draggedRow?.key) return
            }
            // Dispatch from the MODEL captured at drag start, never from bindingAdapterPosition:
            // it reads NO_POSITION in exactly the cancelled-drag case this path must survive.
            val row = draggedRow
            val targetId = groupTargetId
            val targetGroup = groupTarget
            val moved = dragMoved      // Chrome k.m() `s`
            val acted = dragActed      // Chrome k.m() `r`
            clearDropTarget(); dragHolder = null; draggedRow = null; dragTX = 0f; dragTY = 0f
            dragMoved = false; dragActed = false
            // v2.3.0-beta-2 (Chrome): live reflow already committed the position during the drag
            // (onMove), so there is NO reorder dispatch left here - only a group join, or the
            // hold-release tap. Any translation sets `moved` and any action sets `acted`, so a
            // failed rearrange (drag into the pinned boundary, past the last row) can never open
            // a tab: those all translated before the release.
            when {
                row is Row.Card && targetId != null && targetId != row.tab.id -> groupByDrag(row.tab.id, targetId)
                row is Row.Card && targetGroup != null -> {   // join the group card the card covers
                    core.tabs.setTabGroup(row.tab.id, targetGroup.id)
                    rebuild()
                    browser?.snack(getString(R.string.group_created))
                }
                row is Row.Card && !moved && !acted -> {      // Chrome k.m(): hold-release opens the tab
                    browser?.showTab(row.tab)
                    dismiss()
                }
            }
            if (dragPendingRebuild) { dragPendingRebuild = false; rebuild() }
        }
        override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(vh, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                dragHolder = vh
                draggedRow = vh?.let { adapter.rows.getOrNull(it.bindingAdapterPosition) }
                dragTX = 0f; dragTY = 0f
                dragMoved = false; dragActed = false
                swipeHapticked = false
                clearDropTarget()
                // Chrome (l.a state 2): the dragged card sits at 0.8 scale / 0.8 alpha, 218ms.
                vh?.itemView?.let { v ->
                    v.animate().cancel()
                    v.animate().alpha(0.8f).scaleX(0.8f).scaleY(0.8f).setDuration(218L).start()
                }
            } else if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                swipeHapticked = false
            } else if (vh == null) {
                // Runs right before clearView: a visual net only (state must survive for dispatch).
                // Snap instead of animating back: a pending animator could land on a holder that
                // was already rebound to another tab (recycled mid-gesture).
                dragHolder?.itemView?.let { v ->
                    v.animate().cancel()
                    v.alpha = 1f; v.scaleX = 1f; v.scaleY = 1f
                }
            }
        }
        override fun onChildDraw(c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean) {
            // v2.3.0-beta-2: track the dragged card's drawn offset for updateDropTarget (touch
            // events can lag a frame behind the draw; clearView reads the flags, not the offset).
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && vh === dragHolder) {
                dragTX = dX; dragTY = dY
                // Chrome k.m() `s`: ANY translation suppresses the hold-release tap. dX/dY are the
                // drawn offset from the CURRENT layout slot (mSelectedStart is fixed at select()),
                // so a live reflow can also make them non-zero - but a reflow only ever happens
                // after the gesture translated, so a pure hold-release still sees dragMoved == false.
                if (dX != 0f || dY != 0f) dragMoved = true
            }
            if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX != 0f) {
                c.drawRect(0f, vh.itemView.top.toFloat(), rv.width.toFloat(), vh.itemView.bottom.toFloat(), swipePaint)
                // Chrome k.n: fade to alpha 0.2 over 144dp of travel, one haptic when first crossed.
                val fade = 144 * resources.displayMetrics.density
                vh.itemView.alpha = max(0.2f, 1f - (abs(dX) * 0.8f) / fade)
                if (abs(dX) >= fade && !swipeHapticked) {
                    vh.itemView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    swipeHapticked = true
                }
            }
            super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
        }
    })

    // ------------------------------------------------------------------ selection / bulk actions

    private fun setSelectionMode(on: Boolean) {
        if (selectionMode == on) return
        // v2.1.10 (A9): a second finger tapping "Select" mid-drag would notifyDataSetChanged
        // and cancel the drag (see onTabUpdated); the drag wins.
        if (dragHolder != null) return
        selectionMode = on
        if (!on) selected.clear()
        selectionBar.isVisible = on
        selectButton.alpha = if (on) 1f else 0.7f
        adapter.notifyDataSetChanged()
        updateSelectionBar()
    }

    private fun toggleSelection(tab: Tab) {
        if (!selected.remove(tab.id)) selected += tab.id
        adapter.refreshTab(tab)
        updateSelectionBar()
    }

    private fun toggleSelectAll() {
        val visible = adapter.rows.filterIsInstance<Row.Card>().map { it.tab.id }
        if (selected.size == visible.size) selected.clear() else { selected.clear(); selected += visible }
        adapter.notifyDataSetChanged()
        updateSelectionBar()
    }

    private fun updateSelectionBar() {
        if (!selectionMode) return
        selectionCount.text = getString(R.string.selected_fmt, selected.size)
        val visible = adapter.rows.count { it is Row.Card }
        selectAllButton.text = getString(if (selected.isNotEmpty() && selected.size == visible) R.string.clear_selection else R.string.select_all)
        val allPinned = selected.isNotEmpty() && selected.all { core.tabs.get(it)?.pinned == true }
        pinButton.text = getString(if (allPinned) R.string.unpin else R.string.pin)
    }

    private inline fun withSelection(block: (List<String>) -> Unit) {
        val ids = selected.toList()
        if (ids.isEmpty()) { browser?.snack(getString(R.string.nothing_selected)); return }
        block(ids)
        setSelectionMode(false)
    }

    private fun closeSelected() {
        val ids = selected.toList()
        if (ids.isEmpty()) { browser?.snack(getString(R.string.nothing_selected)); return }
        val doClose = {
            val closed = core.tabs.closeTabs(ids)
            browser?.onTabsClosed(closed)
            browser?.offerUndo(closed)          // v2.1.7 (issue I): confirmation stays, Undo added
            setSelectionMode(false)
        }
        if (ids.size == 1) doClose() else MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.close_tabs_fmt, ids.size)).setMessage(R.string.confirm)
            .setPositiveButton(R.string.close_tab) { _, _ -> doClose() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun archiveSelected() = withSelection { ids ->
        val archived = core.tabs.archiveTabs(ids)
        browser?.onTabsClosed(archived)
        offerArchiveUndo(archived)
    }

    /**
     * Archiving is fully reversible, so v2.1.7 (issue I) swaps the plain toast for a Snackbar with
     * Undo: [TabManager.unarchiveTabs] brings the same tabs back, they stay in their group and pinned
     * state, and their session is untouched. The sheet refreshes itself through [onTabsChanged].
     */
    private fun offerArchiveUndo(archived: List<Tab>) {
        if (archived.isEmpty()) return
        val ids = archived.map { it.id }
        // Both messages are resolved NOW, while the fragment is still attached: the Undo action runs
        // later, when the sheet may already be dismissed (Fragment.getString() needs a context).
        val message = getString(R.string.tabs_archived_fmt, archived.size)
        val restored = getString(R.string.tabs_unarchived_fmt, ids.size)
        browser?.snackUndo(message) {
            core.tabs.unarchiveTabs(ids)
            browser?.snack(restored)
        }
    }

    private fun moveSelected(anchor: View) {
        val sid = sessionId ?: return
        val ids = selected.toList()
        if (ids.isEmpty()) { browser?.snack(getString(R.string.nothing_selected)); return }
        pickGroup(anchor, sid) { gid -> core.tabs.setTabsGroup(ids, gid); setSelectionMode(false) }
    }

    private fun groupSelected(anchor: View) {
        val sid = sessionId ?: return
        val ids = selected.toList()
        if (ids.isEmpty()) { browser?.snack(getString(R.string.nothing_selected)); return }
        GroupEditDialog.show(anchor, null) { name, color ->
            val g = core.tabs.createGroup(sid, name.ifBlank { getString(R.string.group_default_name) }, color)
            core.tabs.setTabsGroup(ids, g.id)
            setSelectionMode(false)
        }
    }

    /** Group chooser: existing groups, "No group", "New group…". */
    private fun pickGroup(anchor: View, sid: String, onPicked: (String?) -> Unit) {
        val groups = core.tabs.groupsFor(sid)
        val names = groups.map { it.name } + getString(R.string.no_group) + getString(R.string.new_group)
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.move_to_group).setItems(names.toTypedArray()) { _, which ->
            when {
                which < groups.size -> onPicked(groups[which].id)
                which == groups.size -> onPicked(null)
                else -> GroupEditDialog.show(anchor, null) { name, color ->
                    onPicked(core.tabs.createGroup(sid, name.ifBlank { getString(R.string.group_default_name) }, color).id)
                }
            }
        }.show()
    }

    // ------------------------------------------------------------------ menus

    private fun showOverflow(anchor: View) {
        val sid = sessionId ?: return
        val b = browser ?: return
        val popup = PopupMenu(requireContext(), anchor)
        val m = popup.menu
        m.add(0, 1, 0, R.string.recently_closed).isEnabled = core.tabs.hasRecentlyClosed(sid)
        val archived = core.tabs.archivedCountFor(sid)
        m.add(0, 2, 1, getString(R.string.archived_tabs) + if (archived > 0) " ($archived)" else "")
        m.add(0, 3, 2, R.string.workspaces)
        m.add(0, 4, 3, R.string.close_all)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> TabDialogs.recentlyClosed(b, core, sid) { t -> if (t != null) { b.showTab(t); dismiss() } }
                2 -> TabDialogs.archived(b, core, sid) { restored -> restored.firstOrNull()?.let { b.showTab(it) }; if (restored.isNotEmpty()) dismiss() }
                3 -> TabDialogs.workspaces(b, core, sid) { t -> if (t != null) { b.showTab(t); dismiss() } }
                4 -> MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.close_all).setMessage(R.string.confirm)
                    .setPositiveButton(R.string.close_all) { _, _ -> b.closeAllTabs(sid); dismiss() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            true
        }
        popup.show()
    }

    private fun showTabMenu(anchor: View, tab: Tab) {
        val sid = tab.sessionId
        val popup = PopupMenu(requireContext(), anchor)
        val menu = popup.menu
        menu.add(0, 1, 0, if (tab.pinned) R.string.unpin_tab else R.string.pin_tab)
        menu.add(0, 2, 1, if (tab.groupId == null) R.string.add_to_group else R.string.move_to_group)
        if (tab.groupId != null) menu.add(0, 3, 2, R.string.remove_from_group)
        menu.add(0, 4, 3, R.string.archive_tab)
        menu.add(0, 5, 4, R.string.select_tabs)
        menu.add(0, 6, 5, R.string.close_tab)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> core.tabs.setPinned(listOf(tab.id), !tab.pinned)
                2 -> pickGroup(anchor, sid) { gid -> core.tabs.setTabGroup(tab.id, gid) }
                3 -> core.tabs.setTabGroup(tab.id, null)
                4 -> { val a = core.tabs.archiveTabs(listOf(tab.id)); browser?.onTabsClosed(a); offerArchiveUndo(a) }
                5 -> { setSelectionMode(true); toggleSelection(tab) }
                6 -> { browser?.closeTab(tab, undo = true) ?: core.tabs.closeTab(tab.id); rebuild() }
            }
            true
        }
        popup.show()
    }

    private fun showGroupMenu(anchor: View, g: TabGroup) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menuInflater.inflate(R.menu.menu_group_item, popup.menu)
        val groups = core.tabs.groupsFor(g.sessionId)
        val idx = groups.indexOfFirst { it.id == g.id }
        popup.menu.findItem(R.id.action_group_up).isVisible = idx > 0
        popup.menu.findItem(R.id.action_group_down).isVisible = idx in 0 until groups.size - 1
        popup.menu.add(0, ID_GROUP_ARCHIVE, 100, R.string.archive_group_tabs)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_group_new_tab -> newTabInGroup(g)
                R.id.action_group_rename -> GroupEditDialog.show(anchor, g) { name, color -> core.tabs.renameGroup(g.id, name, color) }
                R.id.action_group_up -> core.tabs.moveGroup(g.sessionId, idx, idx - 1)
                R.id.action_group_down -> core.tabs.moveGroup(g.sessionId, idx, idx + 1)
                R.id.action_group_close_tabs -> { val closed = core.tabs.closeGroupTabs(g.id); browser?.onTabsClosed(closed); browser?.offerUndo(closed) }
                R.id.action_group_ungroup -> core.tabs.ungroup(g.id)
                ID_GROUP_ARCHIVE -> { val a = core.tabs.archiveTabs(core.tabs.tabsInGroup(g.id).map { it.id }); browser?.onTabsClosed(a); offerArchiveUndo(a) }
                R.id.action_group_delete -> MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.delete_group_and_tabs)
                    .setMessage(getString(R.string.delete_group_confirm, g.name, core.tabs.tabsInGroup(g.id).size))
                    .setPositiveButton(R.string.delete) { _, _ -> val closed = core.tabs.tabsInGroup(g.id); core.tabs.deleteGroupWithTabs(g.id); browser?.onTabsClosed(closed) }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            true
        }
        popup.show()
    }

    private fun newTabInGroup(g: TabGroup) {
        val b = browser ?: return
        b.newTab(groupId = g.id)
        dismiss()
    }

    // ------------------------------------------------------------------ adapter

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        val rows = mutableListOf<Row>()

        init { setHasStableIds(true) }

        fun submit(list: List<Row>) { rows.clear(); rows.addAll(list); notifyDataSetChanged() }
        fun refreshTab(tab: Tab) { val i = rows.indexOfFirst { it is Row.Card && it.tab.id == tab.id }; if (i >= 0) notifyItemChanged(i) }

        override fun getItemId(position: Int): Long = rows[position].key.hashCode().toLong()
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Header -> 0
            is Row.Card -> 1
            is Row.GroupCard -> 2
        }
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return when (viewType) {
                0 -> HeaderVH(inf.inflate(R.layout.item_tab_group, parent, false))
                2 -> GroupCardVH(inf.inflate(R.layout.item_tab_group_card, parent, false))
                else -> CardVH(inf.inflate(R.layout.item_tab, parent, false))
            }
        }
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            // v2.3.0-beta-2 (Chrome): exact cell height on cards; headers keep their own height.
            if (cellHeightPx > 0 && rows[position] !is Row.Header) {
                val lp = holder.itemView.layoutParams
                if (lp.height != cellHeightPx) { lp.height = cellHeightPx; holder.itemView.layoutParams = lp }
            }
            when (val row = rows[position]) {
                is Row.Header -> (holder as HeaderVH).bind(row)
                is Row.Card -> (holder as CardVH).bind(row.tab)
                is Row.GroupCard -> (holder as GroupCardVH).bind(row.group)
            }
        }
    }

    private inner class HeaderVH(v: View) : RecyclerView.ViewHolder(v) {
        private val toggle: ImageView = v.findViewById(R.id.groupToggle)
        private val dot: View = v.findViewById(R.id.groupDot)
        private val name: TextView = v.findViewById(R.id.groupName)
        private val count: TextView = v.findViewById(R.id.groupCount)
        private val add: ImageButton = v.findViewById(R.id.groupAdd)
        private val more: ImageButton = v.findViewById(R.id.groupMore)
        fun bind(h: Row.Header) {
            // v2.3.0-beta-1: groups have their own card (GroupCardVH) - only section anchors remain.
            when (h.section) {
                Section.PINNED -> {
                    name.text = getString(R.string.pinned_tabs); count.text = core.tabs.pinnedTabs(sessionId ?: "").size.toString()
                    toggle.isVisible = true; toggle.setImageResource(R.drawable.ic_pin)
                    dot.isVisible = false; add.isVisible = false; more.isVisible = false
                    toggle.setOnClickListener(null)
                    itemView.setOnClickListener(null)
                }
                else -> {
                    name.text = getString(R.string.ungrouped_tabs); count.text = ""
                    toggle.isVisible = false; dot.isVisible = false; add.isVisible = false; more.isVisible = false
                    toggle.setOnClickListener(null)
                    itemView.setOnClickListener(null)
                }
            }
        }
    }

    /**
     * v2.3.0-beta-1: one cell for a whole group - 2x2 preview mosaic (+N overlay past 3 members),
     * colour dot + name + menu. Tapping opens the group detail view; long-press drags the card
     * to reorder groups (drop on it while dragging a tab = join).
     */
    private inner class GroupCardVH(v: View) : RecyclerView.ViewHolder(v) {
        private val card: MaterialCardView = v.findViewById(R.id.gcCard)
        private val ring: View = v.findViewById(R.id.dropRing)
        private val tiles = listOf<ImageView>(
            v.findViewById(R.id.tile1), v.findViewById(R.id.tile2), v.findViewById(R.id.tile3), v.findViewById(R.id.tile4)
        )
        private val moreCount: TextView = v.findViewById(R.id.tileMore)
        private val dot: View = v.findViewById(R.id.gcDot)
        private val name: TextView = v.findViewById(R.id.gcName)
        private val menu: View = v.findViewById(R.id.gcMore)

        fun bind(g: TabGroup) {
            // v2.3.0-beta-2 (review fix): same ring/shape hygiene as CardVH.bind - keep the drop
            // ring and 0.8 shrink only while THIS row is the live target.
            val targeted = ringShownKey == Row.GroupCard(g).key
            if (targeted) ringShown = itemView
            else if (ringShown === itemView) { ringShown = null; ringShownKey = null }
            ring.isVisible = targeted
            card.scaleX = if (targeted) 0.8f else 1f
            card.scaleY = if (targeted) 0.8f else 1f
            val members = core.tabs.tabsInGroup(g.id).filter { !it.pinned }
            name.text = g.name
            dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(g.color) }
            for (i in tiles.indices) {
                val member = members.getOrNull(i)
                if (member != null) bindTile(tiles[i], member) else { tiles[i].tag = null; tiles[i].setImageDrawable(null) }
            }
            val overflow = members.size > 3
            tiles[3].isVisible = !overflow
            moreCount.isVisible = overflow
            if (overflow) moreCount.text = "+" + (members.size - 3)
            // v2.3.0-beta-1: a group card tap opens the detail view - never while selecting
            // (entering would retainAll the selection down to this group's members only).
            // v2.3.0-beta-2: listener on the INNER card - the item root is now a FrameLayout
            // (drop ring + card) and clicks land on the card child, not the root.
            card.setOnClickListener { if (!selectionMode) enterGroupView(g) }
            menu.setOnClickListener { showGroupMenu(it, g) }
        }

        /** Mosaic tile: RAM preview, else the persisted JPEG decoded off-thread (view-tag guard). */
        private fun bindTile(iv: ImageView, tab: Tab) {
            val bmp = tab.thumbnail
            if (bmp != null && !bmp.isRecycled) { iv.setImageBitmap(bmp); return }
            iv.setImageDrawable(null)
            val id = tab.id
            if (iv.tag == id) return
            iv.tag = id
            core.scope.launch(Dispatchers.IO) {
                val disk = ThumbnailStore.load(id)
                withContext(Dispatchers.Main) {
                    if (iv.tag != id) return@withContext
                    // A fresher capture may have arrived while decoding - never clobber it with disk.
                    val fresh = tab.thumbnail
                    when {
                        fresh != null && !fresh.isRecycled -> iv.setImageBitmap(fresh)
                        disk != null -> { core.tabs.storeThumbnail(tab, disk); iv.setImageBitmap(disk) }
                    }
                }
            }
        }
    }

    /**
     * v2.3.0-beta-1: preview for a card - RAM first, otherwise the persisted JPEG decoded
     * off-thread. The view tag guards against a recycled holder binding a stale decode.
     */
    private fun bindThumb(iv: ImageView, placeholder: ImageView, tab: Tab) {
        val bmp = tab.thumbnail
        if (bmp != null && !bmp.isRecycled) { iv.setImageBitmap(bmp); iv.isVisible = true; placeholder.isVisible = false; return }
        iv.setImageDrawable(null); iv.isVisible = false
        placeholder.isVisible = true
        placeholder.setImageResource(if (tab.isStartPage) R.drawable.ic_search else R.drawable.ic_language)
        val id = tab.id
        if (iv.tag == id) return   // a decode for this tab is already in flight (or ran and found nothing)
        iv.tag = id
        core.scope.launch(Dispatchers.IO) {
            val disk = ThumbnailStore.load(id)
            withContext(Dispatchers.Main) {
                if (iv.tag != id) return@withContext   // holder rebound onto another tab
                // A capture may have landed while decoding - the fresh RAM frame wins over stale disk.
                val fresh = tab.thumbnail
                if (fresh != null && !fresh.isRecycled) { iv.setImageBitmap(fresh); iv.isVisible = true; placeholder.isVisible = false; return@withContext }
                if (disk != null) {
                    core.tabs.storeThumbnail(tab, disk)   // promote to the RAM LRU so later binds skip disk
                    iv.setImageBitmap(disk); iv.isVisible = true; placeholder.isVisible = false
                }
            }
        }
    }

    /** v2.3.0-beta-1: favicon for a card header - RAM first, then the persisted PNG (same tag guard). */
    private fun bindFavicon(iv: ImageView, tab: Tab) {
        val bmp = tab.favicon
        if (bmp != null && !bmp.isRecycled) { iv.setImageBitmap(bmp); iv.isVisible = true; return }
        iv.isVisible = false   // no icon yet - the header reads clean without one
        val id = tab.id
        if (iv.tag == id) return
        iv.tag = id
        core.scope.launch(Dispatchers.IO) {
            val disk = ThumbnailStore.loadFavicon(id)
            withContext(Dispatchers.Main) {
                if (iv.tag != id) return@withContext
                if (disk != null) { tab.favicon = disk; iv.setImageBitmap(disk); iv.isVisible = true }
            }
        }
    }

    private inner class CardVH(v: View) : RecyclerView.ViewHolder(v) {
        private val card: MaterialCardView = v.findViewById(R.id.tabCard)
        private val ring: View = v.findViewById(R.id.dropRing)
        private val groupColor: View = v.findViewById(R.id.tabGroupColor)
        private val thumb: ImageView = v.findViewById(R.id.tabThumbnail)
        private val placeholder: ImageView = v.findViewById(R.id.tabPlaceholder)
        private val fav: ImageView = v.findViewById(R.id.tabFavicon)
        private val title: TextView = v.findViewById(R.id.tabTitle)
        private val live: View = v.findViewById(R.id.tabLive)
        private val pin: View = v.findViewById(R.id.tabPinned)
        private val more: View = v.findViewById(R.id.tabMore)
        private val close: View = v.findViewById(R.id.tabClose)
        private val check: CheckBox = v.findViewById(R.id.tabCheck)
        private val strokeColor = MaterialColors.getColor(v, androidx.appcompat.R.attr.colorPrimary)
        private val strokePx = (2 * v.resources.displayMetrics.density).toInt()

        fun bind(tab: Tab) {
            // v2.3.0-beta-2 (review fix): a reflow rebinds every visible row - a recycled holder
            // must not keep another row's drop ring / 0.8 shrink, and the target row must keep
            // them even when it moved to a different holder.
            val targeted = ringShownKey == Row.Card(tab).key
            if (targeted) ringShown = itemView
            else if (ringShown === itemView) { ringShown = null; ringShownKey = null }
            ring.isVisible = targeted
            card.scaleX = if (targeted) 0.8f else 1f
            card.scaleY = if (targeted) 0.8f else 1f
            title.text = tab.displayTitle(itemView.context)
            live.isVisible = tab.isLive
            pin.isVisible = tab.pinned
            val g = core.tabs.group(tab.groupId)
            groupColor.isVisible = g != null
            if (g != null) groupColor.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(g.color) }
            bindThumb(thumb, placeholder, tab)
            bindFavicon(fav, tab)
            val isCurrent = browser?.currentTabIdOrNull() == tab.id
            card.strokeWidth = if (isCurrent) strokePx else 0
            card.strokeColor = strokeColor
            val sel = selectionMode && tab.id in selected
            check.isVisible = selectionMode
            check.isChecked = sel
            close.isVisible = !selectionMode
            more.isVisible = !selectionMode
            card.isChecked = sel
            // v2.3.0-beta-2: listener on the INNER card - the item root is now a FrameLayout
            // (drop ring + card) and clicks land on the card child, not the root.
            card.setOnClickListener { if (selectionMode) toggleSelection(tab) else { browser?.showTab(tab); dismiss() } }
            check.setOnClickListener { toggleSelection(tab) }
            close.setOnClickListener { browser?.closeTab(tab, undo = true) ?: core.tabs.closeTab(tab.id); rebuild() }
            more.setOnClickListener { showTabMenu(it, tab) }
        }
    }

    private companion object {
        const val ID_GROUP_ARCHIVE = 9101
    }
}
