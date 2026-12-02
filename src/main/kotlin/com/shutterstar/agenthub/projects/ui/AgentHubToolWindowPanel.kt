package com.shutterstar.agenthub.projects.ui

import com.intellij.icons.AllIcons

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.AsyncProcessIcon
import com.intellij.util.ui.JBUI
import com.shutterstar.agenthub.AgentDetector
import com.shutterstar.agenthub.AgentSettingsState
import com.shutterstar.agenthub.DetectionResultsWatcher
import com.shutterstar.agenthub.TerminalCommandRunner
import com.shutterstar.agenthub.environment.config.discovery.ConfigDiscoveryService
import com.shutterstar.agenthub.environment.discovery.AgentEnvironmentDiscoveryService
import com.shutterstar.agenthub.environment.discovery.ProjectEnvironmentDiscoveryService
import com.shutterstar.agenthub.environment.instructions.discovery.InstructionDiscoveryService
import com.shutterstar.agenthub.environment.mcp.discovery.McpDiscoveryService
import com.shutterstar.agenthub.environment.persistence.EnvironmentIndexService
import com.shutterstar.agenthub.environment.persistence.SkillBrowserIndexService
import com.shutterstar.agenthub.environment.skills.discovery.SkillDiscoveryService
import com.shutterstar.agenthub.environment.skills.model.SkillScope
import com.shutterstar.agenthub.environment.skills.sync.SkillSyncApplicationService
import com.shutterstar.agenthub.environment.skills.sync.persistence.SkillOwnershipStateService
import com.shutterstar.agenthub.environment.skills.sync.persistence.SkillSyncAuditStateService
import com.shutterstar.agenthub.environment.skills.sync.persistence.SkillSyncSettingsStateService
import com.shutterstar.agenthub.environment.skills.ui.SkillBrowserContext
import com.shutterstar.agenthub.environment.skills.ui.SkillBrowserController
import com.shutterstar.agenthub.environment.skills.ui.SkillBrowserDiscovery
import com.shutterstar.agenthub.environment.skills.ui.SkillSnapshotCache
import com.shutterstar.agenthub.environment.skills.ui.SkillBrowserState
import com.shutterstar.agenthub.environment.skills.ui.SkillMutationController
import com.shutterstar.agenthub.environment.skills.sync.UndoAvailability
import com.shutterstar.agenthub.environment.skills.ui.SkillHistoryItem
import com.shutterstar.agenthub.environment.skills.ui.SkillSyncSettingsDialog
import com.shutterstar.agenthub.environment.skills.ui.SkillsPanel
import com.shutterstar.agenthub.projects.launch.NativeImportCommands
import com.shutterstar.agenthub.projects.discovery.AgentProjectProviders
import com.shutterstar.agenthub.projects.model.DiscoveredProject
import com.shutterstar.agenthub.projects.model.ProjectIdentity
import com.shutterstar.agenthub.projects.model.ProjectVisibility
import com.shutterstar.agenthub.projects.persistence.ProjectIndexService
import com.shutterstar.agenthub.storage.AgentHubStorage
import com.shutterstar.agenthub.storage.PersistedIndexWarmup
import com.shutterstar.agenthub.storage.SharedStateChangeMonitor
import com.shutterstar.agenthub.usage.discovery.UsageDiscoveryService
import com.shutterstar.agenthub.usage.model.UsageSourceCatalog
import com.shutterstar.agenthub.usage.persistence.UsageCacheService
import com.shutterstar.agenthub.usage.ui.UsageController
import com.shutterstar.agenthub.usage.ui.UsageControllerState
import com.shutterstar.agenthub.usage.ui.UsagePanel
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.GridBagLayout
import java.awt.KeyboardFocusManager
import java.beans.PropertyChangeListener
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

class AgentHubToolWindowPanel(
    private val project: Project,
    private val indexService: ProjectIndexService = ProjectIndexService.getInstance(),
) : JPanel(BorderLayout()), Disposable {
    // The search bar sits *below* the Projects/Agents/Skills tab strip (in LeftAlignedTabbedPane's
    // header slot), so the selected tab title itself says what is being searched — no separate
    // "Projects:" prefix label is needed any more.
    private val searchField = SearchTextField(false)
    private val refreshButton = JButton(AllIcons.Actions.Refresh)
    // Visible only while a Projects/Agents refresh is running — the status bar text alone sits
    // outside the tables' sightline and is easy to miss.
    private val refreshSpinner = AsyncProcessIcon("AgentHub tool window refresh").apply { isVisible = false }
    // Only agents whose CLI the latest detection found installed are shown anywhere in this window;
    // every discovery service below gets the same predicate so hidden providers never run.
    private val isAgentVisible: (String) -> Boolean = { AgentSettingsState.getInstance().isAgentVisible(it) }
    private val environmentDiscovery = ProjectEnvironmentDiscoveryService(
        skillDiscovery = SkillDiscoveryService(isAgentVisible = isAgentVisible),
        mcpDiscovery = McpDiscoveryService(isAgentVisible = isAgentVisible),
        instructionDiscovery = InstructionDiscoveryService(isAgentVisible = isAgentVisible),
        configDiscovery = ConfigDiscoveryService(isAgentVisible = isAgentVisible),
        persist = EnvironmentIndexService.getInstance()::record,
        isAgentVisible = isAgentVisible,
        partition = AgentHubStorage::runtimeId,
    )
    private val agentEnvironmentDiscovery = AgentEnvironmentDiscoveryService(environmentDiscovery, isAgentVisible = isAgentVisible)
    // One list/details divider position for the Projects, Agents and Skills tabs.
    private val splitProportion = SharedSplitProportion()
    private val environmentSummaries: EnvironmentSummaryCoordinator = EnvironmentSummaryCoordinator(
        environmentDiscovery = environmentDiscovery,
        agentEnvironmentDiscovery = agentEnvironmentDiscovery,
        cachedEnvironment = { EnvironmentIndexService.getInstance().cachedEnvironment(it) },
        projects = { projects },
        sessionlessAgentIds = ::sessionlessAgentIds,
        publishProjectLabels = { projectsPanel.setEnvironmentLabels(it) },
        publishAgentLabels = { agentsPanel.setEnvironmentLabels(it) },
        refreshDetails = {
            projectsPanel.refreshDetails()
            agentsPanel.refreshDetails()
        },
        executor = { ApplicationManager.getApplication().executeOnPooledThread(it) },
        deliver = { callback -> ApplicationManager.getApplication().invokeLater({ callback() }, ModalityState.any()) },
        isDisposed = { disposed || project.isDisposed },
    )
    private val sessionLauncher = SessionLauncher(project) { disposed }
    private val sessionActions = SessionActions(
        resume = sessionLauncher::resume,
        openTranscript = sessionLauncher::openTranscript,
        reveal = sessionLauncher::revealTranscript,
        openIn = sessionLauncher::openIn,
        importTargets = { session -> NativeImportCommands.targets(session.agentId, session.nativeResumeId).filter(isAgentVisible) },
    )
    private val projectsPanel = ProjectsPanel(
        project,
        AgentHubUiComponents::displayName,
        environmentDiscovery,
        openSkill = ::navigateToSkill,
        sessionActions = sessionActions,
        splitProportion = splitProportion,
        retryEnvironment = environmentSummaries::retryProject,
        hasEnvironmentFailure = environmentSummaries::hasProjectFailure,
    )
    private val agentsPanel = AgentsPanel(
        project,
        environmentDiscovery,
        agentEnvironmentDiscovery,
        openSkill = ::navigateToSkill,
        openProject = ::navigateToProject,
        sessionActions = sessionActions,
        splitProportion = splitProportion,
        retryEnvironment = environmentSummaries::retryAgent,
        hasEnvironmentFailure = environmentSummaries::hasAgentFailure,
        signInToUsage = { agentId -> signInToUsage(agentId) },
    )
    private val skillSyncService = SkillSyncApplicationService.getInstance()
    private val skillsPanel: SkillsPanel = SkillsPanel(
        requestContext = { skillsController.refresh(it) },
        openSkill = { openSkillFile(it) },
        revealSkill = { revealSkillDirectory(it) },
        shareSkill = { skillMutationController.share(it) },
        startSharingSkill = { row, agentId -> skillMutationController.startSharing(row, agentId) },
        promoteSkill = { skillMutationController.promote(it) },
        resyncSkill = { row, agentId -> skillMutationController.resync(row, agentId) },
        stopSharingSkill = { row, agentId -> skillMutationController.stopSharing(row, agentId) },
        removeRedundantCopy = { row, agentId -> skillMutationController.removeRedundantCopy(row, agentId) },
        resolveVersions = { row, sides -> skillMutationController.resolveVersions(row, sides) },
        owningAgent = { path, candidates, scope, project ->
            runCatching { skillSyncService.owningAgentId(Path.of(path), candidates, scope, project) }.getOrNull()
        },
        owningAgentStrict = { path, candidates, scope, project ->
            runCatching { skillSyncService.owningAgentId(Path.of(path), candidates, scope, project, exactPrimaryOnly = true) }.getOrNull()
        },
        hasHistory = { row -> skillSyncService.historyFor(row.skill, row.context.scope, row.context.project).isNotEmpty() },
        historyEntries = { row ->
            val entries = skillSyncService.historyFor(row.skill, row.context.scope, row.context.project).take(HISTORY_PAGE_LIMIT)
            val availability = runCatching { skillSyncService.undoAvailability(entries.mapTo(mutableSetOf()) { it.operationId }) }
                .getOrDefault(UndoAvailability(emptySet(), emptySet()))
            entries.map { SkillHistoryItem(it, it.operationId in availability.undoable, it.operationId in availability.backupRemoved) }
        },
        undoOperation = { operationId -> skillMutationController.undoOperation(operationId) },
        restoreBackup = { row -> skillMutationController.restoreBackup(row) },
        retryFailedTargetIds = { row -> skillMutationController.failedTargetIds(row) },
        retryFailedTargets = { row -> skillMutationController.retryFailedTargets(row) },
        repairAllSkill = { row -> skillMutationController.repairAll(row) },
        managedTargetIds = { row -> skillSyncService.managedTargetIds(row.skill, row.context.scope, row.context.project) },
        isManagedOccurrence = { row ->
            row.source.agentId != null &&
                row.source.agentId in skillSyncService.managedTargetIds(row.skill, row.context.scope, row.context.project)
        },
        syncTargetIds = skillSyncService::adapterTargetIds,
        canReplaceCopyWithLink = skillSyncService::canReplaceCopyWithLink,
        openSettings = {
            val dialog = SkillSyncSettingsDialog(project, skillSyncService.currentSettings())
            if (dialog.showAndGet()) {
                dialog.result?.let(skillSyncService::updateSettings)
                // The Agents page offers Stop Sharing for existing targets only while the setting is on.
                skillsPanel.refresh()
            }
        },
        manageExistingTargets = { skillSyncService.currentSettings().manageExistingTargets },
        migrateDuplicates = { skills, context -> skillMutationController.migrateDuplicates(skills, context) },
        cancelBulkMigration = { skillMutationController.cancelBulkMigration() },
        failedBulkMigrationCount = { skillMutationController.failedBulkMigrationCount() },
        retryBulkFailures = { skills, context -> skillMutationController.retryBulkFailures(skills, context) },
        countMigratable = { skills, context -> skillMutationController.migratableCount(skills, context) },
        countRedundantCopies = { groups -> skillMutationController.redundantCopyCount(groups) },
        cleanUpRedundantCopies = { groups -> skillMutationController.cleanUpRedundantCopies(groups) },
        splitProportion = splitProportion,
    )
    private val skillsDiscovery = SkillBrowserDiscovery(
        discovery = SkillDiscoveryService(isAgentVisible = isAgentVisible),
        targetStatuses = { skill, context -> skillSyncService.targetStatuses(skill, context.scope, context.project) },
        backupSkillIds = { skills, context -> skillSyncService.skillIdsWithBackups(skills, context.scope, context.project) },
        projectsWithSkills = { skillProjectsWithSkills },
    )
    private val skillSnapshotCache = SkillSnapshotCache(
        indexedSkills = { SkillBrowserIndexService.getInstance().cachedSkills(it) },
        cachedLinkPaths = { SkillBrowserIndexService.getInstance().cachedLinkPaths(it) },
        savedEnvironments = { EnvironmentIndexService.getInstance().cachedEnvironments() },
        isAgentVisible = isAgentVisible,
        projects = { projects },
    )
    private val skillsController: SkillBrowserController = SkillBrowserController(
        executor = { ApplicationManager.getApplication().executeOnPooledThread(it) },
        deliver = { callback -> ApplicationManager.getApplication().invokeLater({
            if (!disposed && !project.isDisposed) callback()
        }, ModalityState.any()) },
        discover = { context ->
            val startPartition = AgentHubStorage.runtimeId()
            skillsDiscovery.discover(context).also { snapshot ->
                if (snapshot.warnings.isEmpty() && AgentHubStorage.runtimeId() == startPartition) {
                    runCatching { SkillBrowserIndexService.getInstance().record(
                        context.key,
                        snapshot.skills,
                        snapshot.sourceStats.filterValues { it.isLink }.keys,
                    ) }
                }
            }
        },
        cachedSnapshot = skillSnapshotCache::snapshot,
        changed = ::onSkillsStateChanged,
    )
    private val skillMutationController = SkillMutationController(
        project = project,
        service = skillSyncService,
        executor = { ApplicationManager.getApplication().executeOnPooledThread(it) },
        deliver = { callback -> ApplicationManager.getApplication().invokeLater({
            if (!disposed && !project.isDisposed) callback()
        }, ModalityState.any()) },
        statusSink = ::showSkillsOperationStatus,
        notify = { action, message, type -> DetectionResultsWatcher.showNotification(project, action, message, type) },
        bulkStateChanged = skillsPanel::setBulkMigrationRunning,
        refresh = { selector ->
            environmentDiscovery.invalidateAll()
            projectsPanel.refreshDetails()
            agentsPanel.refreshDetails()
            environmentSummaries.update()
            if (selector != null) skillsPanel.refreshPreferring(selector) else skillsPanel.refresh()
        },
    )
    private val usageDiscovery = UsageDiscoveryService(
        isAgentVisible = isAgentVisible,
        liveQueriesEnabled = { AgentSettingsState.getInstance().usageLiveQueriesEnabled },
        previousSnapshots = { UsageCacheService.getInstance().cachedSnapshots() },
    )
    private val usagePanel = UsagePanel(
        openAgent = ::navigateToAgent,
        signIn = { agentId -> signInToUsage(agentId) },
        onRefreshRequested = { refreshUsage(force = true) },
        onLiveQueriesToggled = { enabled ->
            AgentSettingsState.getInstance().setUsageLiveQueriesEnabled(enabled)
        },
        onOnlyWithLimitsToggled = { enabled ->
            AgentSettingsState.getInstance().setUsageOnlyWithLimits(enabled)
        },
        splitProportion = splitProportion,
    )
    private var usageLoading = false
    private val usageController = UsageController(
        executor = { ApplicationManager.getApplication().executeOnPooledThread(it) },
        deliver = { callback -> ApplicationManager.getApplication().invokeLater({
            if (!disposed && !project.isDisposed) callback()
        }, ModalityState.any()) },
        discover = { currentProjects -> usageDiscovery.discover(currentProjects) },
        cached = {
            val cache = UsageCacheService.getInstance()
            cache.cachedSnapshots(isAgentVisible) to cache.lastRefreshedAt()
        },
        recordCache = { discovered -> UsageCacheService.getInstance().record(discovered) },
        isLiveEnabled = { AgentSettingsState.getInstance().usageLiveQueriesEnabled },
        formatWarning = { agentId, message -> "${AgentHubUiComponents.displayName(agentId)}: $message" },
        onStateChanged = ::onUsageStateChanged,
        hasSlowProviders = { usageDiscovery.hasSlowProviders() },
        discoverSlow = { fast -> usageDiscovery.discoverSlow(fast) },
        partition = AgentHubStorage::runtimeId,
    )
    private val tabs = LeftAlignedTabbedPane()
    private val toolbar = JPanel(BorderLayout(JBUI.scale(AgentHubUiComponents.CONTROL_GAP), 0)).apply {
        isOpaque = false
        border = JBUI.Borders.empty(AgentHubUiComponents.CONTROL_GAP, 0)
    }
    // Tabs currently showing one item's details alone in a narrow layout. Search/filter controls
    // only narrow the (hidden) list there, so the search box is hidden for those tabs (Refresh stays).
    private val detailsOnlyTabs = mutableSetOf<String>()
    private var activeTab = "Projects"
    private var switchingTabs = false
    private val statusLabel = AgentHubUiComponents.wrappingStatusText()
    private var projects: List<DiscoveredProject> = emptyList()
    private var refreshing = false
    private var disposed = false
    private val checkingSharedState = AtomicBoolean()
    private val sharedChanges = SharedStateChangeMonitor()
    private val lastSharedCheckNanos = AtomicLong(System.nanoTime() - SHARED_CHECK_MIN_INTERVAL_NANOS)
    private val sharedFocusListener = PropertyChangeListener { event ->
        val focused = event.newValue as? Component
        if (focused != null && SwingUtilities.isDescendingFrom(focused, this)) {
            refreshSharedDataIfChanged(throttle = true)
        }
    }

    /** [throttle]: focus moves inside the panel are frequent; explicit calls (open, Refresh) always check. */
    private fun refreshSharedDataIfChanged(throttle: Boolean = false) {
        if (disposed) return
        if (throttle) {
            val now = System.nanoTime()
            val last = lastSharedCheckNanos.get()
            if (now - last < SHARED_CHECK_MIN_INTERVAL_NANOS || !lastSharedCheckNanos.compareAndSet(last, now)) return
        } else {
            lastSharedCheckNanos.set(System.nanoTime())
        }
        if (!checkingSharedState.compareAndSet(false, true)) return
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val stamp = listOf(
                    indexService.storageStamp(),
                    EnvironmentIndexService.getInstance().storageStamp(),
                    SkillBrowserIndexService.getInstance().storageStamp(),
                    SkillOwnershipStateService.getInstance().storageStamp(),
                    SkillSyncAuditStateService.getInstance().storageStamp(),
                    SkillSyncSettingsStateService.getInstance().storageStamp(),
                    UsageCacheService.getInstance().storageStamp(),
                ).joinToString("|")
                val changed = sharedChanges.observe(stamp)
                if (changed) PersistedIndexWarmup.warm()
                if (changed) ApplicationManager.getApplication().invokeLater({
                    if (!disposed && !project.isDisposed) {
                        environmentDiscovery.invalidateAll()
                        usageController.loadCached()
                        reloadFromCache()
                        skillsPanel.refresh()
                    }
                }, ModalityState.any())
            } finally {
                checkingSharedState.set(false)
            }
        }
    }
    private var skillsOperationStatus: String? = null
    private val skillsStatusClearTimer = javax.swing.Timer(SKILLS_STATUS_VISIBLE_MILLIS) { clearSkillsOperationStatus() }
        .apply { isRepeats = false }

    /**
     * Operation feedback sits on its own line above the summary. Problems and in-progress ("...") messages stay
     * until the next one replaces them; a plain success fades after a while (the notification balloon keeps it).
     */
    private fun showSkillsOperationStatus(message: String, sticky: Boolean) {
        skillsStatusClearTimer.stop()
        skillsOperationStatus = message
        if (!sticky && !message.endsWith("…")) skillsStatusClearTimer.start()
        render()
    }

    private fun clearSkillsOperationStatus() {
        if (disposed) return
        skillsOperationStatus = null
        render()
    }
    private val skillProjectScanGeneration = AtomicLong()
    /** Candidate list for the "all projects" skill-scope selection; kept current by [updateSkillProjects]. */
    private var skillProjectsWithSkills: List<DiscoveredProject> = emptyList()
    private val refreshSubscription = indexService.addRefreshListener {
        ApplicationManager.getApplication().invokeLater {
            if (!disposed) {
                // A refresh initiated elsewhere must also invalidate this window's detail caches - unless it
                // found the same projects and agents, in which case the environments are still current (they
                // also expire by themselves after a few minutes).
                if (!refreshing && EnvironmentSummaryCoordinator.inputs(indexService.cachedProjects()) != EnvironmentSummaryCoordinator.inputs(projects)) {
                    environmentDiscovery.invalidateAll()
                }
                reloadFromCache()
            }
        }
    }

    // Shown instead of the tabs while there is no completed detection for the current environment
    // (first run, environment switch, failed detection): no agent data is displayed unverified.
    private val checkingSpinner = AsyncProcessIcon("AgentHub installed agent detection")
    private val checkingLabel = JBLabel()
    private val checkingRetry = ActionLink("Detect installed agents") { retryDetection() }
    private val checkingPanel = JPanel(GridBagLayout()).apply {
        val column = JPanel().apply {
            isOpaque = false
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            checkingSpinner.alignmentX = Component.CENTER_ALIGNMENT
            checkingLabel.alignmentX = Component.CENTER_ALIGNMENT
            checkingRetry.alignmentX = Component.CENTER_ALIGNMENT
            add(checkingSpinner)
            add(Box.createVerticalStrut(JBUI.scale(AgentHubUiComponents.CONTROL_GAP)))
            add(checkingLabel)
            add(Box.createVerticalStrut(JBUI.scale(AgentHubUiComponents.CONTROL_GAP)))
            add(checkingRetry)
        }
        add(column)
    }
    private val cards = CardLayout()
    private val content = JPanel(cards)
    private val detectionSubscription = AgentSettingsState.getInstance().addDetectionListener {
        ApplicationManager.getApplication().invokeLater({
            if (!disposed && !project.isDisposed) onInstalledAgentsChanged()
        }, ModalityState.any())
    }

    private val projectViewSubscription = AgentSettingsState.getInstance().addProjectViewListener {
        ApplicationManager.getApplication().invokeLater({
            if (!disposed && !project.isDisposed) render()
        }, ModalityState.any())
    }

    private val usageSettingsSubscription = AgentSettingsState.getInstance().addUsageSettingsListener {
        ApplicationManager.getApplication().invokeLater({
            if (!disposed && !project.isDisposed) {
                usagePanel.setLiveQueriesEnabled(AgentSettingsState.getInstance().usageLiveQueriesEnabled)
                usageController.resetCooldown()
                refreshUsage(force = true)
            }
        }, ModalityState.any())
    }

    init {
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .addPropertyChangeListener("permanentFocusOwner", sharedFocusListener)
        refreshSharedDataIfChanged()
        activePanelCount.incrementAndGet()
        border = JBUI.Borders.empty(AgentHubUiComponents.PANEL_INSET)
        searchField.textEditor.emptyText.text = "Search projects"
        searchField.textEditor.accessibleContext.accessibleName = "Search projects"
        refreshButton.toolTipText = "Refresh project index"
        refreshButton.accessibleContext.accessibleName = "Refresh project index"
        val refreshBox = JPanel(BorderLayout(JBUI.scale(AgentHubUiComponents.SMALL_GAP), 0)).apply {
            isOpaque = false
            add(refreshSpinner, BorderLayout.WEST)
            add(refreshButton, BorderLayout.EAST)
        }
        toolbar.add(searchField, BorderLayout.CENTER)
        toolbar.add(refreshBox, BorderLayout.EAST)

        tabs.addTab("Projects", projectsPanel)
        tabs.addTab("Agents", agentsPanel)
        tabs.addTab("Skills", skillsPanel)
        tabs.addTab("Usage", usagePanel)
        tabs.setHeader(toolbar)

        statusLabel.border = JBUI.Borders.emptyTop(AgentHubUiComponents.CONTROL_GAP)
        content.add(tabs, CARD_MAIN)
        content.add(checkingPanel, CARD_CHECKING)
        add(content, BorderLayout.CENTER)
        updateInstallationCard()
        add(statusLabel, BorderLayout.SOUTH)

        searchField.textEditor.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(event: DocumentEvent) { if (!switchingTabs) render() }
            override fun removeUpdate(event: DocumentEvent) { if (!switchingTabs) render() }
            override fun changedUpdate(event: DocumentEvent) { if (!switchingTabs) render() }
        })
        refreshButton.addActionListener { refresh() }
        skillsPanel.onClearSearch = { searchField.text = "" }
        skillsPanel.onSummaryChanged = { if (activeTab == "Skills") updateSkillsStatus() }
        usagePanel.onClearSearch = { searchField.text = "" }
        usagePanel.onSummaryChanged = { if (activeTab == "Usage") updateUsageStatus() }
        projectsPanel.onClearSearch = { searchField.text = "" }
        agentsPanel.onClearSearch = { searchField.text = "" }
        projectsPanel.onDetailsOnlyChanged = { setDetailsOnly("Projects", it) }
        agentsPanel.onDetailsOnlyChanged = { setDetailsOnly("Agents", it) }
        skillsPanel.onDetailsOnlyChanged = { setDetailsOnly("Skills", it) }
        usagePanel.onDetailsOnlyChanged = { setDetailsOnly("Usage", it) }
        tabs.addSelectionListener {
            activeTab = tabs.selectedTitle() ?: "Projects"
            switchingTabs = true
            try {
                searchField.text = ""
            } finally {
                switchingTabs = false
            }
            val label = when (activeTab) {
                "Skills" -> "Search skills"
                "Agents" -> "Search agents"
                "Usage" -> "Search usage"
                else -> "Search projects"
            }
            searchField.textEditor.emptyText.text = label
            searchField.textEditor.accessibleContext.accessibleName = label
            refreshButton.toolTipText = when (activeTab) {
                "Skills" -> "Refresh skills in this scope"
                "Usage" -> "Refresh usage limits"
                else -> "Refresh project index"
            }
            refreshButton.accessibleContext.accessibleName = refreshButton.toolTipText
            val activeLoading = when (activeTab) {
                "Skills" -> false
                "Usage" -> usageLoading
                else -> refreshing
            }
            refreshSpinner.isVisible = activeLoading
            if (activeLoading) refreshSpinner.resume() else refreshSpinner.suspend()
            refreshButton.isEnabled = !activeLoading
            if (activeTab == "Skills") skillsPanel.showDefaultContent()
            render()
            when (activeTab) {
                "Skills" -> Unit
                "Usage" -> usagePanel.showDefaultContent()
                "Agents" -> agentsPanel.showDefaultContent()
                else -> projectsPanel.showDefaultContent()
            }
            updateToolbarVisibility()
        }
        usagePanel.setLiveQueriesEnabled(AgentSettingsState.getInstance().usageLiveQueriesEnabled)
        usagePanel.setOnlyWithLimits(AgentSettingsState.getInstance().usageOnlyWithLimits)
        usageController.loadCached()
        reloadFromCache()
        skillsPanel.refresh()
        if (!indexService.hasLiveResults()) refresh()
    }

    private fun updateInstallationCard() {
        val settings = AgentSettingsState.getInstance()
        val known = settings.isInstallationKnown()
        val failed = settings.detectionFailed
        checkingLabel.text = if (failed) "Could not detect installed agents." else "Checking installed agents…"
        checkingRetry.isVisible = failed
        checkingSpinner.isVisible = !failed
        if (known || failed) checkingSpinner.suspend() else checkingSpinner.resume()
        cards.show(content, if (known) CARD_MAIN else CARD_CHECKING)
        statusLabel.isVisible = known
    }

    private fun retryDetection() {
        checkingRetry.isVisible = false
        checkingSpinner.isVisible = true
        checkingSpinner.resume()
        checkingLabel.text = "Checking installed agents…"
        AgentDetector.detectAndNotify(project)
    }

    /**
     * The installed-agent set changed (startup detection, Detect, a Settings install/uninstall, a
     * WSL switch): drop everything derived from the old set and re-read it. The index itself is
     * re-discovered by [ProjectIndexService]'s own detection hook; until that lands, the filtered
     * cache already hides removed agents.
     */
    private fun onInstalledAgentsChanged() {
        environmentDiscovery.invalidateAll()
        updateInstallationCard()
        usagePanel.setLiveQueriesEnabled(AgentSettingsState.getInstance().usageLiveQueriesEnabled)
        usageController.resetCooldown()
        usageController.loadCached()
        reloadFromCache()
        skillsPanel.refresh()
    }

    private fun setDetailsOnly(tab: String, detailsOnly: Boolean) {
        if (detailsOnly) detailsOnlyTabs += tab else detailsOnlyTabs -= tab
        updateToolbarVisibility()
    }

    private fun updateToolbarVisibility() {
        // Only the search box has nothing to narrow in a details-only layout; Refresh stays reachable there.
        searchField.isVisible = activeTab !in detailsOnlyTabs
    }

    private fun reloadFromCache() {
        projects = indexService.cachedProjects()
        updateSkillProjects()
        environmentSummaries.update()
        refreshUsage()
        render()
    }

    /** Installed agents without a single indexed session: still listed, because their environment exists. */
    private fun sessionlessAgentIds(): Set<String> {
        val withSessions = projects.flatMapTo(mutableSetOf()) { project -> project.agents.map { it.agentId } }
        return DISCOVERABLE_AGENT_IDS.filterTo(sortedSetOf()) { it !in withSessions && isAgentVisible(it) }
    }

    private fun updateSkillProjects() {
        val ticket = skillProjectScanGeneration.incrementAndGet()
        val path = project.basePath
        val current = path?.let {
            DiscoveredProject(ProjectIdentity("ide:$it", it, null, null), project.name, it, null, null, null, emptyList(), null)
        }
        val candidates = projects + listOfNotNull(current)
        val saved = EnvironmentIndexService.getInstance().cachedEnvironments()
        val cachedCandidates = candidates.filter { candidate ->
            saved[candidate.identity.id]?.skills?.any { skill ->
                skill.scope == SkillScope.PROJECT && skill.compatibleAgents.any(isAgentVisible)
            } == true
        }
        skillProjectsWithSkills = cachedCandidates
        skillsPanel.setProjects(cachedCandidates)
        ApplicationManager.getApplication().executeOnPooledThread {
            val withSkills = candidates.filter(skillsDiscovery::hasSkills)
            ApplicationManager.getApplication().invokeLater({
                if (!disposed && !project.isDisposed && ticket == skillProjectScanGeneration.get()) {
                    skillProjectsWithSkills = withSkills
                    skillsPanel.setProjects(withSkills)
                }
            }, ModalityState.any())
        }
    }

    private fun onSkillsStateChanged(state: SkillBrowserState) {
        skillsPanel.showState(state)
        if (activeTab != "Skills") return
        refreshSpinner.isVisible = state.loading
        if (state.loading) refreshSpinner.resume() else refreshSpinner.suspend()
        refreshButton.isEnabled = !state.loading
    }

    private fun signInToUsage(agentId: String) {
        UsageSourceCatalog.loginCommand(agentId)?.let { command ->
            TerminalCommandRunner.run(project, "🤖 ${AgentHubUiComponents.displayName(agentId)} · Sign in", command)
        }
    }

    private fun onUsageStateChanged(state: UsageControllerState) {
        usageLoading = state.loading
        usagePanel.setState(state.snapshots, state.warnings, state.loading, state.refreshedAt)
        agentsPanel.setUsageSnapshots(state.snapshots)
        if (activeTab != "Usage") return
        refreshSpinner.isVisible = state.loading
        if (state.loading) refreshSpinner.resume() else refreshSpinner.suspend()
        refreshButton.isEnabled = !state.loading
        updateUsageStatus()
    }

    private fun refreshUsage(force: Boolean = false) {
        usageController.refresh(projects, force = force)
    }

    private fun refresh() {
        refreshSharedDataIfChanged()
        if (activeTab == "Skills") {
            skillsPanel.refresh()
            return
        }
        if (activeTab == "Usage") {
            refreshUsage(force = true)
            return
        }
        environmentDiscovery.invalidateAll()
        refreshing = true
        refreshButton.isEnabled = false
        refreshSpinner.isVisible = true
        refreshSpinner.resume()
        render()
        indexService.refreshInBackground().whenComplete { result, error ->
            ApplicationManager.getApplication().invokeLater {
                if (disposed) return@invokeLater
                refreshing = false
                if (activeTab != "Skills" && activeTab != "Usage") {
                    refreshButton.isEnabled = true
                    refreshSpinner.suspend()
                    refreshSpinner.isVisible = false
                }
                if (error == null) {
                    projects = indexService.cachedProjects()
                    updateSkillProjects()
                    environmentSummaries.update()
                    refreshUsage()
                    val warningStatus = result.warnings.takeIf { it.isNotEmpty() }?.joinToString(", ") { warning ->
                        "${AgentHubUiComponents.displayName(warning.agentId)}: ${warning.message}"
                    }
                    render(warningStatus?.let { "Updated with warnings · $it" })
                } else {
                    render("Project discovery failed; showing the cached index")
                }
            }
        }
    }

    private fun render(statusOverride: String? = null) {
        val query = searchField.text
        if (activeTab == "Skills") {
            skillsPanel.setQuery(query)
            updateSkillsStatus()
            return
        }
        if (activeTab == "Usage") {
            usagePanel.setQuery(query)
            updateUsageStatus()
            return
        }
        val settings = AgentSettingsState.getInstance()
        val withProjects = if (settings.showDeletedProjects) projects else projects.filterNot { it.missing }
        val shown = if (settings.showEmptySessions) withProjects else ProjectVisibility.withoutEmptySessions(withProjects)
        val deletedLabel = shown.count { it.missing }.takeIf { it > 0 }?.let { " · $it deleted" }.orEmpty()
        val filteredProjects = ProjectIndexUiModel.filterProjects(shown, query, AgentHubUiComponents::displayName)
        val sessionless = sessionlessAgentIds()
        val agents = ProjectIndexUiModel.agents(shown, query, sessionless, AgentHubUiComponents::displayName)
        val filtered = query.isNotBlank()
        projectsPanel.setProjects(filteredProjects, refreshing, filtered)
        agentsPanel.setAgents(agents, shown, refreshing, filtered)

        val sessionCount = shown.sumOf { project -> project.agents.sumOf { it.sessionCount } }
        val agentCount = shown.flatMap { it.agents }.map { it.agentId }.toSet().size + sessionless.size
        val refreshedAt = indexService.lastRefreshedAt()?.let(AgentHubUiFormat.dateTime::format)
        val counts = if (activeTab == "Agents") {
            "${ProjectIndexUiModel.countLabel(agents.size, agentCount, "agents", filtered)} · ${shown.size} projects$deletedLabel · $sessionCount sessions"
        } else {
            "${ProjectIndexUiModel.countLabel(filteredProjects.size, shown.size, "projects", filtered)}$deletedLabel · $sessionCount sessions"
        }
        statusLabel.text = statusOverride ?: when {
            refreshing -> "Refreshing project index…"
            refreshedAt != null -> "$counts · Updated $refreshedAt"
            else -> "Project index has not been refreshed yet"
        }
    }

    private fun updateSkillsStatus() {
        val summary = skillsPanel.summaryText.ifBlank { "No skills discovered in this scope" }
        statusLabel.text = listOfNotNull(skillsOperationStatus, summary).joinToString("\n")
    }

    private fun updateUsageStatus() {
        statusLabel.text = usagePanel.summaryText
    }

    override fun dispose() {
        disposed = true
        skillsStatusClearTimer.stop()
        projectsPanel.dispose()
        agentsPanel.dispose()
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .removePropertyChangeListener("permanentFocusOwner", sharedFocusListener)
        skillProjectScanGeneration.incrementAndGet()
        environmentSummaries.dispose()
        refreshSpinner.dispose()
        skillsController.close()
        skillMutationController.close()
        usageController.close()
        refreshSubscription.close()
        detectionSubscription.close()
        projectViewSubscription.close()
        usageSettingsSubscription.close()
        checkingSpinner.dispose()
        if (activePanelCount.decrementAndGet() == 0) {
            indexService.cancelActiveRefresh()
        }
    }

    private fun openSkillFile(path: Path) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val file = runCatching {
                if (Files.isRegularFile(path)) LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path) else null
            }.getOrNull()
            ApplicationManager.getApplication().invokeLater({
                if (disposed || project.isDisposed) return@invokeLater
                if (file != null) OpenFileDescriptor(project, file).navigate(true)
                else skillsPanel.showFileError("SKILL.md is no longer available. Refresh the skill list.")
            }, ModalityState.any())
        }
    }

    private fun revealSkillDirectory(path: Path) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val directory = runCatching { AgentHubFileActions.directoryToReveal(path) }.getOrNull()
            ApplicationManager.getApplication().invokeLater({
                if (disposed || project.isDisposed) return@invokeLater
                if (directory != null) AgentHubFileActions.revealDirectoryOrFile(directory)
                else skillsPanel.showFileError("The skill directory is no longer available. Refresh the skill list.")
            }, ModalityState.any())
        }
    }

    /** Deep link from the Agents tab's project list: show that project on the Projects tab. */
    private fun navigateToProject(projectId: String) {
        tabs.select("Projects")
        if (!projectsPanel.selectProject(projectId)) {
            // Filtered out by the Projects tab's own search text: clear it and retry once.
            searchField.text = ""
            render()
            projectsPanel.selectProject(projectId)
        }
    }

    /** Deep link from the Usage tab: open that agent's details on the Agents tab. */
    private fun navigateToAgent(agentId: String) {
        tabs.select("Agents")
        if (!agentsPanel.selectAgent(agentId)) {
            searchField.text = ""
            render()
            agentsPanel.selectAgent(agentId)
        }
    }

    private fun navigateToSkill(
        scope: SkillScope,
        skillId: String,
        sourcePath: String?,
        explicitProject: DiscoveredProject?,
    ) {
        val selectedProject = if (scope == SkillScope.PROJECT) {
            explicitProject ?: projects.firstOrNull { candidate ->
                val root = runCatching { Path.of(SkillBrowserContext.projectPath(candidate)).toAbsolutePath().normalize() }.getOrNull()
                val source = sourcePath?.let { runCatching { Path.of(it).toAbsolutePath().normalize() }.getOrNull() }
                root != null && source?.startsWith(root) == true
            }
        } else {
            null
        }
        if (scope == SkillScope.PROJECT && selectedProject == null) {
            skillsPanel.showFileError("The skill's project could not be resolved. Refresh the project index.")
            return
        }
        tabs.select("Skills")
        skillsPanel.navigateTo(SkillBrowserContext(scope, selectedProject), skillId, sourcePath)
    }

    companion object {
        /** The History page lists this many newest operations of a skill (the audit trail itself is capped at 1000). */
        private const val HISTORY_PAGE_LIMIT = 50
        /** A plain success message in the Skills status line fades after this long. */
        private const val SKILLS_STATUS_VISIBLE_MILLIS = 15_000
        /** Agents the tool window can discover sessions for (one project provider each); static, as the init block already needs it. */
        private val DISCOVERABLE_AGENT_IDS: Set<String> get() = AgentProjectProviders.agentIds
        /** Focus changes inside the panel check the shared files for foreign changes at most this often. */
        private val SHARED_CHECK_MIN_INTERVAL_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
        private const val CARD_MAIN = "main"
        private const val CARD_CHECKING = "checking"
        // ProjectIndexService is an app-level singleton shared across all open project windows;
        // only cancel its in-flight refresh once the last observing panel is gone.
        private val activePanelCount = AtomicInteger(0)
    }
}
