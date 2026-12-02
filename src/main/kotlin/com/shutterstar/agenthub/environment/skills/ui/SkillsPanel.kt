package com.shutterstar.agenthub.environment.skills.ui

import com.intellij.icons.AllIcons
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.shutterstar.agenthub.environment.skills.model.AgentSkill
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.model.SkillSource
import com.shutterstar.agenthub.environment.skills.sync.migration.BulkMigrationDetector
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.projects.ui.AgentHubUiComponents
import com.shutterstar.agenthub.projects.ui.CollapsibleWarningBar
import com.shutterstar.agenthub.projects.ui.DetailsHeader
import com.shutterstar.agenthub.projects.ui.DetailsTitle
import com.shutterstar.agenthub.projects.ui.LeftAlignedTabbedPane
import com.shutterstar.agenthub.projects.ui.ListHoverTracker
import com.shutterstar.agenthub.projects.ui.RendererToolTipList
import com.shutterstar.agenthub.projects.ui.ResponsiveMasterDetail
import com.shutterstar.agenthub.projects.ui.SharedSplitProportion
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Path
import javax.swing.AbstractAction
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.ToolTipManager

/** First Skills UI increment: inspect actual sources; all file mutations remain in the sync layer. */
internal class SkillsPanel(
    private val requestContext: (SkillBrowserContext) -> Unit,
    private val openSkill: (Path) -> Unit,
    private val revealSkill: (Path) -> Unit,
    private val shareSkill: (SkillOccurrenceRow) -> Unit = {},
    private val startSharingSkill: (SkillOccurrenceRow, String) -> Unit = { _, _ -> },
    private val promoteSkill: (SkillOccurrenceRow) -> Unit = {},
    private val resyncSkill: (SkillOccurrenceRow, String) -> Unit = { _, _ -> },
    private val stopSharingSkill: (SkillOccurrenceRow, String) -> Unit = { _, _ -> },
    /** Removes an agent's own link/copy of the shared skill (reviewed plan, backed up first). */
    private val removeRedundantCopy: (SkillOccurrenceRow, String) -> Unit = { _, _ -> },
    /** Opens the one comparison dialog: the row's skill against another version (see [SkillActionModel.versionSides]). */
    private val resolveVersions: (SkillOccurrenceRow, VersionSides) -> Unit = { _, _ -> },
    /** Which candidate agent really owns the skill directory at a path (agents read each other's folders); null = unknown. */
    private val owningAgent: (path: String, candidateAgentIds: List<String>, scope: SkillScope, project: DiscoveredProject?) -> String? =
        { _, candidates, _, _ -> candidates.firstOrNull() },
    /** Like [owningAgent] but only the agent whose own skill directory it is (what the clean-up uses to tell redundant copies). */
    private val owningAgentStrict: (path: String, candidateAgentIds: List<String>, scope: SkillScope, project: DiscoveredProject?) -> String? =
        { _, candidates, _, _ -> candidates.firstOrNull() },
    private val hasHistory: (SkillOccurrenceRow) -> Boolean = { false },
    /** Every recorded operation for the row's skill, newest first (the History page lists them all). */
    private val historyEntries: (SkillOccurrenceRow) -> List<SkillHistoryItem> = { emptyList() },
    /** Previews and reverses one past operation by id (the History page's Undo button). */
    private val undoOperation: (String) -> Unit = {},
    private val restoreBackup: (SkillOccurrenceRow) -> Unit = {},
    private val hasBackups: (SkillOccurrenceRow) -> Boolean = { false },
    private val retryFailedTargetIds: (SkillOccurrenceRow) -> Set<String> = { emptySet() },
    private val retryFailedTargets: (SkillOccurrenceRow) -> Unit = {},
    private val repairAllSkill: (SkillOccurrenceRow) -> Unit = {},
    private val managedTargetIds: (SkillOccurrenceRow) -> Set<String> = { emptySet() },
    private val isManagedOccurrence: (SkillOccurrenceRow) -> Boolean = { false },
    private val syncTargetIds: () -> Set<String> = { emptySet() },
    /** True when an agent's identical copy can be swapped for a link (it has a linking adapter and links are the preferred mode). */
    private val canReplaceCopyWithLink: (String) -> Boolean = { true },
    private val openSettings: () -> Unit = {},
    private val migrateDuplicates: (List<AgentSkill>, SkillBrowserContext) -> Unit = { _, _ -> },
    private val cancelBulkMigration: () -> Unit = {},
    private val failedBulkMigrationCount: () -> Int = { 0 },
    private val retryBulkFailures: (List<AgentSkill>, SkillBrowserContext) -> Unit = { _, _ -> },
    /** How many skills "Migrate duplicates" would list (installed agents only); the default ignores who is installed. */
    private val countMigratable: (List<AgentSkill>, SkillBrowserContext) -> Int = { skills, _ -> BulkMigrationDetector().detect(skills).size },
    private val countRedundantCopies: (List<SkillGroup>) -> Int = { 0 },
    private val cleanUpRedundantCopies: (List<SkillGroup>) -> Unit = {},
    private val displayName: (String) -> String = AgentHubUiComponents::displayName,
    private val agentIcon: (String) -> Icon? = AgentHubUiComponents::faviconFor,
    /** True while the "Manage existing skills" setting is on: links/copies AgentHub did not create can be stopped too. */
    private val manageExistingTargets: () -> Boolean = { false },
    splitProportion: SharedSplitProportion = SharedSplitProportion(),
) : JPanel(BorderLayout()) {
    private val scope = JComboBox(SkillScope.entries.toTypedArray())
    private val projectChoice = JComboBox<DiscoveredProject>()
    // Filter state lives in plain fields; the Filters popup is built from it on demand, so only
    // the button (with an active-filter count) takes header space.
    private var stateFilter = SkillBrowserFilter.ALL
    private var ownershipFilter = SkillOwnershipFilter.ALL
    private var agentFilter: String? = null
    private val filtersButton = JButton("Filters \u25be")
    private val settingsButton = JButton(AllIcons.General.Settings).apply {
        toolTipText = "Skill sync settings"
        accessibleContext.accessibleName = "Skill sync settings"
    }
    private val bulkMigrationButton = JButton("Migrate duplicates…").apply {
        toolTipText = "Review identical copies before promoting and sharing them"
        accessibleContext.accessibleName = "Migrate duplicate skills"
        isVisible = false
    }
    private val redundantCopyButton = JButton("Clean up redundant copies…").apply {
        toolTipText = "Remove the agents' own links or identical copies of shared skills they already read directly"
        accessibleContext.accessibleName = "Clean up redundant skill copies"
        isVisible = false
    }
    private val errorText = SkillDetailsUi.textArea("")
    private val warningBar = CollapsibleWarningBar()
    // GridBagLayout shrinks the buttons toward their minimum size on a narrow panel (their text then gets
    // an ellipsis) instead of clipping it like a FlowLayout would.
    private val migrationRow = JPanel(java.awt.GridBagLayout()).apply {
        alignmentX = Component.LEFT_ALIGNMENT
        border = JBUI.Borders.empty(0, AgentHubUiComponents.TEXT_LEFT_INSET, AgentHubUiComponents.CONTROL_GAP, 0)
        bulkMigrationButton.minimumSize = Dimension(JBUI.scale(96), bulkMigrationButton.preferredSize.height)
        add(
            bulkMigrationButton,
            GridBagConstraints().apply { anchor = GridBagConstraints.WEST; gridx = 0; insets = JBUI.insetsRight(AgentHubUiComponents.CONTROL_GAP) },
        )
        redundantCopyButton.minimumSize = Dimension(JBUI.scale(96), redundantCopyButton.preferredSize.height)
        add(
            redundantCopyButton,
            GridBagConstraints().apply { anchor = GridBagConstraints.WEST; gridx = 1; weightx = 1.0 },
        )
        isVisible = false
    }
    private val listModel = DefaultListModel<SkillOccurrenceRow>()
    private val list = RendererToolTipList(listModel)
    private val hover = ListHoverTracker(list)
    private val listPage = JPanel(BorderLayout())
    private val listContent = JPanel(BorderLayout())
    private val listScrollPane = AgentHubUiComponents.alignedBorderlessScrollPane(list)
    private val details = JPanel(BorderLayout())
    private val empty = JPanel(BorderLayout())
    private val emptyText = JBLabel("Discovering skills…")
    private val clearFilters = JButton("Clear filters")
    private val filterSummary = AgentHubUiComponents.wrappingStatusText()
    private val filterStatus = AgentHubUiComponents.filterStatusRow(filterSummary, clearFilters)
    private val responsive = ResponsiveMasterDetail(
        list = listPage,
        details = details,
        backButtonText = "Skills",
        hasSelection = { selectedOccurrence != null },
        onBack = ::returnToList,
        selectionTitle = { selectedOccurrence?.let { DetailsTitle(it.title) } },
        splitProportion = splitProportion,
    )
    private val detailsHeader = DetailsHeader()
    private val detailTabs = LeftAlignedTabbedPane()
    private var shownRowKey: String? = null
    private var snapshot: SkillBrowserSnapshot? = null
    private var allRows: List<SkillOccurrenceRow> = emptyList()
    private var query = ""
    private var loading = false
    private var error: String? = null
    private var updatingControls = false
    private var updatingList = false
    private var lastRequestedContext: String? = null
    private var pendingSelector: ((SkillOccurrenceRow) -> Boolean)? = null
    private var pendingNavigation = false
    private var bulkRunning = false

    /** Fires while a narrow layout shows a skill's details alone; the host hides its search box. */
    var onDetailsOnlyChanged: (Boolean) -> Unit = {}
    var onSummaryChanged: (String) -> Unit = {}
    var summaryText: String = ""
        private set

    val selectedOccurrence: SkillOccurrenceRow? get() = list.selectedValue
    val occurrenceCount: Int get() = listModel.size()

    private val filtersPopup = SkillFiltersPopup(
        state = { stateFilter },
        ownership = { ownershipFilter },
        agent = { agentFilter },
        agentIds = ::availableAgentIds,
        displayName = displayName,
        agentIcon = agentIcon,
        change = ::setFilters,
    )
    private val actionModel = SkillActionModel(
        snapshot = { snapshot },
        openSkill = openSkill,
        revealSkill = revealSkill,
        shareSkill = shareSkill,
        startSharingSkill = startSharingSkill,
        promoteSkill = promoteSkill,
        resyncSkill = resyncSkill,
        stopSharingSkill = stopSharingSkill,
        removeRedundantCopy = removeRedundantCopy,
        resolveVersions = resolveVersions,
        owningAgent = owningAgent,
        owningAgentStrict = owningAgentStrict,
        hasHistory = hasHistory,
        restoreBackup = restoreBackup,
        hasBackups = hasBackups,
        retryFailedTargetIds = retryFailedTargetIds,
        retryFailedTargets = retryFailedTargets,
        syncTargetIds = syncTargetIds,
        canReplaceCopyWithLink = canReplaceCopyWithLink,
        displayName = displayName,
        manageExistingTargets = manageExistingTargets,
    )

    private val detailsUi = SkillDetailsUi(openSkill, revealSkill)
    private val detailPages = SkillDetailPages(
        ui = detailsUi,
        actionModel = actionModel,
        snapshot = { snapshot },
        goToSource = ::goToSource,
        openSkill = openSkill,
        revealSkill = revealSkill,
        startSharingSkill = startSharingSkill,
        historyEntries = historyEntries,
        undoOperation = undoOperation,
        managedTargetIds = managedTargetIds,
        repairAllSkill = repairAllSkill,
        syncTargetIds = syncTargetIds,
        displayName = displayName,
        agentIcon = agentIcon,
    )

    /** A fresh tab visit starts at the global list with its default filters and first row. */
    fun showDefaultContent() {
        pendingSelector = null
        pendingNavigation = false
        updatingControls = true
        scope.selectedItem = SkillScope.GLOBAL
        if (projectChoice.itemCount > 0) projectChoice.selectedIndex = 0
        updatingControls = false
        resetFilters()
        query = ""
        responsive.showList()
        contextChanged()
        renderRows()
        if (listModel.size() > 0) {
            list.selectedIndex = 0
            list.ensureIndexIsVisible(0)
        }
        detailTabs.selectFirst()
    }

    init {
        scope.accessibleContext.accessibleName = "Skill scope"
        scope.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(list: JList<*>?, value: Any?, index: Int, selected: Boolean, focus: Boolean): Component =
                super.getListCellRendererComponent(list, if (value == SkillScope.PROJECT) "Project" else "Global", index, selected, focus)
        }
        projectChoice.accessibleContext.accessibleName = "Skill project"
        projectChoice.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(list: JList<*>?, value: Any?, index: Int, selected: Boolean, focus: Boolean): Component {
                val item = value as? DiscoveredProject
                return super.getListCellRendererComponent(list, item?.name ?: "All projects", index, selected, focus).also {
                    putClientProperty("html.disable", true)
                    toolTipText = item?.let(SkillBrowserContext::projectPath)
                }
            }
        }
        filtersButton.accessibleContext.accessibleName = "Skill filters"
        filtersButton.addActionListener { filtersPopup.show(filtersButton) }
        // One row of controls (scope / project / filters / settings); the migration button, error
        // text and warning bar only take space while they have something to say.
        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.emptyTop(AgentHubUiComponents.PANEL_INSET)
        }
        val contextBar = JPanel(BorderLayout(JBUI.scale(AgentHubUiComponents.CONTROL_GAP), 0)).apply {
            alignmentX = Component.LEFT_ALIGNMENT
            border = JBUI.Borders.empty(0, AgentHubUiComponents.TEXT_LEFT_INSET, AgentHubUiComponents.CONTROL_GAP, 0)
            add(scope, BorderLayout.WEST)
            add(projectChoice, BorderLayout.CENTER)
            val trailing = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(AgentHubUiComponents.SMALL_GAP), 0))
            trailing.add(filtersButton)
            trailing.add(settingsButton)
            add(trailing, BorderLayout.EAST)
        }
        errorText.border = JBUI.Borders.empty(0, AgentHubUiComponents.TEXT_LEFT_INSET, AgentHubUiComponents.CONTROL_GAP, 0)
        errorText.alignmentX = Component.LEFT_ALIGNMENT
        errorText.isVisible = false
        header.add(contextBar)
        header.add(migrationRow)
        header.add(errorText)
        header.add(warningBar)
        header.add(filterStatus)
        listPage.add(header, BorderLayout.NORTH)
        listPage.add(listContent, BorderLayout.CENTER)
        responsive.onDetailsOnlyChanged = { onDetailsOnlyChanged(it) }

        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.accessibleContext.accessibleName = "Skill occurrences"
        list.cellRenderer = SkillOccurrenceRenderer(hover, agentIcon, displayName)
        ToolTipManager.sharedInstance().registerComponent(list)
        list.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "open-skill")
        list.actionMap.put("open-skill", object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                if (responsive.isCompact) responsive.showDetailsNow()
                else selectedOccurrence?.skillFile?.let(openSkill)
            }
        })
        listContent.add(listScrollPane, BorderLayout.CENTER)
        empty.border = JBUI.Borders.empty(AgentHubUiComponents.TEXT_LEFT_INSET)
        empty.add(emptyText, BorderLayout.NORTH)
        add(responsive.component, BorderLayout.CENTER)
        clearFilters.addActionListener {
            query = ""
            resetFilters()
            onClearSearch?.invoke()
            renderRows()
        }
        settingsButton.addActionListener { openSettings() }
        bulkMigrationButton.addActionListener {
            if (bulkRunning) {
                cancelBulkMigration()
            } else {
                snapshot?.let {
                    if (failedBulkMigrationCount() > 0) retryBulkFailures(it.skills, it.context)
                    else migrateDuplicates(it.skills, it.context)
                }
            }
        }
        redundantCopyButton.addActionListener { snapshot?.let { cleanUpRedundantCopies(skillGroups(it)) } }
        scope.addActionListener { if (!updatingControls) contextChanged() }
        projectChoice.addActionListener { if (!updatingControls) contextChanged() }
        list.addListSelectionListener {
            if (!it.valueIsAdjusting && !updatingList) {
                renderDetails()
                responsive.selectionChanged()
            }
        }
        com.shutterstar.agenthub.projects.ui.RowContextMenus.install(list, SkillContextMenu(actionModel, managedTargetIds, repairAllSkill, displayName, agentIcon)::create)
        list.addMouseListener(object : MouseAdapter() {

            override fun mouseClicked(event: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(event)) return
                val index = list.locationToIndex(event.point)
                if (index < 0 || list.getCellBounds(index, index)?.contains(event.point) != true) return
                if (event.clickCount == 2) selectedOccurrence?.skillFile?.let(openSkill)
                else responsive.showDetailsNow()
            }

        })
        renderRows()
    }

    var onClearSearch: (() -> Unit)? = null

    fun setProjects(projects: List<DiscoveredProject>) {
        val previous = (projectChoice.selectedItem as? DiscoveredProject)?.let(SkillBrowserContext::projectPath)
        val items = projects.filter { SkillBrowserContext.projectPath(it).isNotBlank() }
            .distinctBy(SkillBrowserContext::projectPath).sortedBy { it.name.lowercase() }
        updatingControls = true
        projectChoice.removeAllItems()
        if (items.isNotEmpty()) {
            // "All projects" (a null item) always leads the list, so it's what a fresh combo box
            // selects by default - a specific project is only pre-selected here to preserve a
            // choice the user already made across a refresh, never guessed on first load.
            projectChoice.addItem(null)
            items.forEach(projectChoice::addItem)
            items.firstOrNull { SkillBrowserContext.projectPath(it) == previous }?.let { projectChoice.selectedItem = it }
        }
        // Global remains the default overall scope on first load; a project is only selected once
        // the user explicitly switches to Project scope.
        if (items.isEmpty()) scope.selectedItem = SkillScope.GLOBAL
        updatingControls = false
        contextChanged()
    }

    fun setQuery(value: String) {
        if (query == value) return
        query = value
        renderRows()
    }

    fun refresh() = currentContext()?.let(requestContext)

    /**
     * Refreshes like [refresh], but once the resulting snapshot arrives, selects the first row
     * matching [matches] instead of preserving the previously selected occurrence — used after a
     * mutation (e.g. Promote) turns the selected occurrence into a different, now-relevant row.
     */
    fun refreshPreferring(matches: (SkillOccurrenceRow) -> Boolean) {
        pendingSelector = matches
        refresh()
    }

    /** Selects another occurrence of the same skill (one of its additional sources) in the list, clearing filters that would hide it. */
    private fun goToSource(row: SkillOccurrenceRow, source: SkillSource) {
        resetFilters()
        query = ""
        onClearSearch?.invoke()
        renderRows { candidate ->
            candidate.skill.identity.id == row.skill.identity.id &&
                candidate.context.key == row.context.key &&
                candidate.source.path == source.path
        }
        scrollSelectedIntoView()
        responsive.showDetailsNow()
    }

    /** Opens the central Skills view at an occurrence selected from Projects/Agents Environment. */
    fun navigateTo(context: SkillBrowserContext, skillId: String, sourcePath: String? = null) {
        updatingControls = true
        scope.selectedItem = context.scope
        if (context.scope == SkillScope.PROJECT) {
            val project = context.project
            if (project == null) {
                if (projectChoice.itemCount > 0) projectChoice.selectedIndex = 0
            } else {
                val wanted = SkillBrowserContext.projectPath(project)
                val matching = (0 until projectChoice.itemCount)
                    .mapNotNull(projectChoice::getItemAt)
                    .firstOrNull { SkillBrowserContext.projectPath(it) == wanted }
                if (matching == null) {
                    if (projectChoice.itemCount == 0) projectChoice.addItem(null)
                    projectChoice.addItem(project)
                }
                projectChoice.selectedItem = matching ?: project
            }
        }
        resetFilters()
        updatingControls = false
        updateProjectChoice()
        query = ""
        onClearSearch?.invoke()
        pendingSelector = { row ->
            row.skill.identity.id == skillId &&
                (context.project == null || row.context.project?.let(SkillBrowserContext::projectPath) ==
                    SkillBrowserContext.projectPath(context.project)) &&
                (sourcePath == null || row.source.path == sourcePath ||
                    row.source.shared && row.skill.sources.any { it.path == sourcePath })
        }
        pendingNavigation = true
        lastRequestedContext = context.key
        responsive.showList()
        requestContext(context)
    }

    fun showState(state: SkillBrowserState) {
        if (state.loading && state.snapshot != null && state.snapshot === snapshot) {
            loading = true
            summaryText = "Discovering skills…"
            onSummaryChanged(summaryText)
            return
        }
        snapshot = state.snapshot
        loading = state.loading
        error = state.error
        // A normal (single-project or global) snapshot is always re-derived from its own context +
        // skills here rather than trusting the stored SkillBrowserSnapshot.rows - a data class
        // copy() (as tests reasonably do to tweak one field) keeps the old rows verbatim, and that
        // staleness would silently show the wrong occurrences. Only the "all projects" aggregate
        // snapshot has no single context to re-derive from, so it alone relies on the stored field.
        val snap = state.snapshot
        val rawRows = when {
            snap == null -> emptyList()
            snap.context.scope == SkillScope.PROJECT && snap.context.project == null -> snap.rows
            else -> SkillBrowserModel.rows(snap)
        }
        // A skill shared with N agents by link would otherwise list N(+1) rows, one per distinct
        // filesystem path, even though only one holds real content - see mergeLinkedOccurrences.
        allRows = SkillBrowserModel.mergeLinkedOccurrences(rawRows) { path -> snap?.sourceStats?.get(path)?.isLink == true }
        // An agent filter for an agent this scope no longer has would hide everything for no visible reason.
        if (agentFilter != null && agentFilter !in availableAgentIds()) agentFilter = null
        updateFiltersButton()
        // SkillBrowserController.refresh() delivers a synchronous "loading" state carrying the
        // stale cached snapshot before the real (background-discovered) one arrives. Consuming the
        // one-shot selector on that intermediate call would apply it to rows that don't yet
        // reflect the mutation it was meant for, then discard it before the real data shows up.
        val selector = if (state.loading) null else pendingSelector.also { pendingSelector = null }
        renderRows(selector)
        if (!state.loading && pendingNavigation) {
            pendingNavigation = false
            if (selector != null && selectedOccurrence?.let(selector) == true) {
                scrollSelectedIntoView()
                responsive.showDetailsNow()
            }
        }
    }

    private fun returnToList() {
        if (scope.selectedItem == SkillScope.PROJECT && projectChoice.itemCount > 0 && projectChoice.selectedIndex != 0) {
            updatingControls = true
            projectChoice.selectedIndex = 0
            updatingControls = false
            contextChanged()
        }
        scrollSelectedIntoView()
        list.requestFocusInWindow()
    }
    private fun scrollSelectedIntoView() {
        val index = list.selectedIndex.takeIf { it >= 0 } ?: return
        list.ensureIndexIsVisible(index)
        // The list may have just been reparented by the compact layout; repeat after Swing lays it out.
        SwingUtilities.invokeLater {
            if (list.selectedIndex == index) list.ensureIndexIsVisible(index)
        }
    }

    fun showFileError(message: String) {
        error = message
        renderRows()
    }

    fun setBulkMigrationRunning(running: Boolean) {
        bulkRunning = running
        renderRows()
    }

    /** The snapshot's skills per concrete context: an "all projects" view is one group per project, each with its own project. */
    private fun skillGroups(snapshot: SkillBrowserSnapshot): List<SkillGroup> =
        snapshot.rows.groupBy({ it.context }, { it.skill }).map { (context, skills) -> SkillGroup(skills.distinctBy { it.identity.id }, context) }

    private fun currentContext(): SkillBrowserContext? {
        val selectedScope = scope.selectedItem as SkillScope
        // A null selection here means either "All projects" (a real, selectable item - itemCount
        // > 0) or "nothing to select" (no project has a skill at all - itemCount == 0). Only the
        // latter is not yet a valid context.
        if (selectedScope == SkillScope.PROJECT && projectChoice.itemCount == 0) return null
        val project = projectChoice.selectedItem as? DiscoveredProject
        return SkillBrowserContext(selectedScope, if (selectedScope == SkillScope.PROJECT) project else null)
    }

    private fun updateProjectChoice() {
        projectChoice.isVisible = scope.selectedItem == SkillScope.PROJECT
        projectChoice.toolTipText = selectedProject?.let(SkillBrowserContext::projectPath)
    }
    private fun contextChanged() {
        updateProjectChoice()
        val context = currentContext() ?: return
        if (context.key == lastRequestedContext) return
        lastRequestedContext = context.key
        responsive.showList()
        requestContext(context)
    }

    /** The project filter's current selection; null means "All projects" - its default. Exposed for tests. */
    internal val selectedProject: DiscoveredProject? get() = projectChoice.selectedItem as? DiscoveredProject

    /** Sets all three filters at once (the Filters popup and tests); the header button follows. */
    internal fun setFilters(state: SkillBrowserFilter, ownership: SkillOwnershipFilter, agentId: String?) {
        stateFilter = state
        ownershipFilter = ownership
        agentFilter = agentId
        updateFiltersButton()
        renderRows()
    }

    internal val activeStateFilter: SkillBrowserFilter get() = stateFilter
    internal val activeOwnershipFilter: SkillOwnershipFilter get() = ownershipFilter
    internal val activeAgentFilter: String? get() = agentFilter

    /** Text of the header Filters button, e.g. "Filters (2) ▾" — exposed so the count can be tested. */
    internal val filtersButtonText: String get() = filtersButton.text

    private fun resetFilters() {
        stateFilter = SkillBrowserFilter.ALL
        ownershipFilter = SkillOwnershipFilter.ALL
        agentFilter = null
        updateFiltersButton()
    }

    private fun updateFiltersButton() {
        val active = listOf(
            stateFilter != SkillBrowserFilter.ALL,
            ownershipFilter != SkillOwnershipFilter.ALL,
            agentFilter != null,
        ).count { it }
        filtersButton.text = if (active > 0) "Filters ($active) \u25be" else "Filters \u25be"
    }

    private fun availableAgentIds(): Set<String> = allRows.flatMap { it.agentIds }.toSortedSet()

    private fun renderRows(selector: ((SkillOccurrenceRow) -> Boolean)? = null) {
        val selectedKey = selectedOccurrence?.key
        val rows = SkillBrowserModel.filter(allRows, query, stateFilter, agentFilter, ownershipFilter, isManagedOccurrence)
        updatingList = true
        listModel.clear()
        listModel.addAll(rows)
        val preferredIndex = selector?.let { rows.indexOfFirst(it) }?.takeIf { it >= 0 }
        val selectedIndex = preferredIndex ?: rows.indexOfFirst { it.key == selectedKey }
        if (rows.isNotEmpty()) list.selectedIndex = selectedIndex.takeIf { it >= 0 } ?: 0
        updatingList = false
        val dashboard = SkillBrowserModel.dashboardSummary(snapshot?.skills.orEmpty())
        val targetHealth = SkillTargetHealth.of(snapshot, allRows, managedTargetIds, syncTargetIds, actionModel::copiedInSync)
        val migrationCount = snapshot?.let { countMigratable(it.skills, it.context) } ?: 0
        val redundantCount = snapshot?.let { countRedundantCopies(skillGroups(it)) } ?: 0
        // The panel renders once during construction, before AgentHubToolWindowPanel has assigned
        // its mutually-referencing mutation controller. No snapshot means there cannot be a retry.
        val failedMigrationCount = if (snapshot == null) 0 else failedBulkMigrationCount()
        bulkMigrationButton.isVisible = bulkRunning || migrationCount > 0 || failedMigrationCount > 0
        redundantCopyButton.isVisible = redundantCount > 0 || bulkRunning
        redundantCopyButton.isEnabled = !bulkRunning
        redundantCopyButton.text = "Clean up redundant copies…"
        migrationRow.isVisible = bulkMigrationButton.isVisible || redundantCopyButton.isVisible
        bulkMigrationButton.text = when {
            bulkRunning -> "Cancel after current skill"
            failedMigrationCount > 0 -> "Retry migration failures ($failedMigrationCount)…"
            else -> "Migrate duplicates…"
        }
        summaryText = if (loading) {
            "Discovering skills…"
        } else {
            buildList {
                dashboard.label.takeIf(String::isNotEmpty)?.let(::add)
                targetHealth.targetsLabel?.let(::add)
                targetHealth.coverageLabel?.let(::add)
                if (rows.isNotEmpty()) add(rows.size.toString() + " of " + allRows.size + " occurrences")
            }.joinToString(" · ")
        }
        onSummaryChanged(summaryText)
        errorText.text = error.orEmpty()
        errorText.isVisible = error != null
        warningBar.setWarnings(snapshot?.warnings.orEmpty().map { it.message })
        emptyText.text = when {
            loading -> "Discovering skills…"
            error != null -> "Skills could not be loaded. Use Refresh to try again."
            allRows.isNotEmpty() -> "No skills match these filters."
            else -> "No skills discovered in this scope."
        }
        val activeFilters = buildList {
            if (query.isNotBlank()) add("Search: ${query.trim()}")
            if (stateFilter != SkillBrowserFilter.ALL) add("State: ${stateFilter.label}")
            if (ownershipFilter != SkillOwnershipFilter.ALL) add("Ownership: ${ownershipFilter.label}")
            agentFilter?.let { add("Agent: ${displayName(it)}") }
        }
        filterSummary.text = "${rows.size} of ${allRows.size} items" +
            activeFilters.takeIf { it.isNotEmpty() }?.joinToString(" · ", " · ").orEmpty()
        filterStatus.isVisible = activeFilters.isNotEmpty()
        clearFilters.isVisible = activeFilters.isNotEmpty()
        val visibleContent = if (rows.isEmpty()) empty else listScrollPane
        if (listContent.getComponent(0) !== visibleContent) {
            listContent.removeAll()
            listContent.add(visibleContent, BorderLayout.CENTER)
            listContent.revalidate()
            listContent.repaint()
        }
        renderDetails()
        responsive.selectionChanged()
    }

    private fun renderDetails() {
        details.removeAll()
        val row = selectedOccurrence
        if (row == null) {
            shownRowKey = null
            details.revalidate()
            details.repaint()
            return
        }
        detailsHeader.set(DetailsTitle(row.title), listOf("${row.contextLabel} \u00b7 ${row.sourceLabel}", row.stateLabel))
        details.add(detailsHeader, BorderLayout.NORTH)
        val pages = buildList<Pair<String, JComponent>> {
            add("Overview" to detailPages.overviewPage(row))
            if (row.source.shared) {
                add("Agents" to detailPages.agentsPage(row))
                if (actionModel.hasHistoryPage(row)) add("History" to detailPages.historyPage(row))
            }
        }
        if (pages.size == 1) {
            // A lone "Overview" tab strip would add a row and no choice: show the page directly.
            details.add(detailsUi.scrollPage(pages.single().second), BorderLayout.CENTER)
        } else {
            detailTabs.setTabs(pages.map { (title, content) -> title to detailsUi.scrollPage(content) })
            // A different skill opens on its first tab; a refresh of the same one keeps the tab being read.
            if (row.key != shownRowKey) detailTabs.selectFirst()
            details.add(detailTabs, BorderLayout.CENTER)
        }
        shownRowKey = row.key
        details.revalidate()
        details.repaint()
    }
}

/**
 * One audit entry as the History page shows it; [undoable] is true while its changes can still be reversed,
 * [backupRemoved] when it could be but a backup it needs is gone.
 */
internal data class SkillHistoryItem(
    val entry: com.shutterstar.agenthub.environment.skills.sync.audit.SyncAuditEntry,
    val undoable: Boolean,
    val backupRemoved: Boolean = false,
)
