package com.localmind.app.ui.agents

import com.localmind.data.memory.Fact
import com.localmind.data.memory.Memory
import kotlinx.coroutines.flow.combine
import com.localmind.app.model.Runners
import com.localmind.app.problems.Problems
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.Approval
import com.localmind.app.agent.PendingApproval
import android.net.Uri
import com.localmind.app.chat.AttachmentException
import com.localmind.app.chat.Library
import com.localmind.app.di.AppScope
import com.localmind.data.search.LibraryFile
import com.localmind.data.search.LocalSearch
import com.localmind.app.goal.ActiveGoal
import com.localmind.app.goal.GoalRunner
import com.localmind.app.goal.Goals
import com.localmind.data.agent.Goal
import kotlinx.coroutines.CoroutineScope
import com.localmind.app.agent.AppTools
import com.localmind.app.agent.McpServers
import com.localmind.app.agent.ServerState
import com.localmind.app.agent.ShizukuShell
import com.localmind.app.agent.ShizukuState
import com.localmind.app.agent.Toolbox
import com.localmind.data.SecretStore
import com.localmind.data.agent.AgentSettings
import com.localmind.data.agent.McpServer
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.data.settings.ToolUse
import com.localmind.skills.Skill
import com.localmind.skills.SkillException
import com.localmind.skills.SkillStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.localmind.app.agent.WebSearch
import com.localmind.app.privacy.LOCAL_ONLY
import com.localmind.app.agent.ToolException
import kotlinx.coroutines.launch
import javax.inject.Inject

/** How it goes with a skill that the user adds. */
sealed interface SkillAdding {
    data object Working : SkillAdding
    data class Done(val skill: Skill) : SkillAdding
    data class Failed(val message: String) : SkillAdding
}

@HiltViewModel
class AgentsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val shell: ShizukuShell,
    private val servers: McpServers,
    private val skillStore: SkillStore,
    toolbox: Toolbox,
    private val goalStore: Goals,
    private val library: Library,
    private val search: LocalSearch,
    private val goalRunner: GoalRunner,
    private val runners: Runners,
    private val memory: Memory,
    private val webSearch: WebSearch,
    @param:AppScope private val appScope: CoroutineScope,
) : ViewModel() {
    val appTools: List<AgentTool> = toolbox.appTools
    val phoneTools: List<AgentTool> = toolbox.phoneTools

    val facts: StateFlow<List<Fact>> = memory.facts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** What the search brings, without a model. */
    val trial = MutableStateFlow<Trial?>(null)

    fun trySearch(query: String) {
        if (query.isBlank() || trial.value is Trial.Running) return
        trial.value = Trial.Running
        viewModelScope.launch {
            trial.value = Trial.Done(
                try {
                    if (settings.options.first().privacy.localOnly) LOCAL_ONLY else webSearch.search(query, 5)
                } catch (e: ToolException) {
                    e.message.orEmpty()
                },
            )
        }
    }

    fun remember(text: String) {
        viewModelScope.launch { memory.remember(text) }
    }

    fun editFact(fact: Fact, text: String) {
        viewModelScope.launch { memory.edit(fact.id, text) }
    }

    fun deleteFact(fact: Fact) {
        viewModelScope.launch { memory.delete(fact.id) }
    }

    /** Null until it has been read. */
    val agent: StateFlow<AgentSettings?> = settings.agent.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val toolUse: StateFlow<ToolUse> = settings.modelSettings.map { it.toolUse ?: ToolUse.DEFAULT }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ToolUse.DEFAULT)
    val shizuku: StateFlow<ShizukuState> = shell.state
    val serverStates: StateFlow<Map<String, ServerState>> = servers.states
    /** Names of all keys that are there. */
    val keys: StateFlow<Set<String>> = secrets.names

    fun change(change: (AgentSettings) -> AgentSettings) {
        viewModelScope.launch { settings.changeAgent(change) }
    }

    /** For all models. */
    fun setToolUse(use: ToolUse) {
        viewModelScope.launch {
            val all: ModelSettings = settings.modelSettings.first()
            settings.setModelSettings(all.copy(toolUse = use.takeIf { it != ToolUse.DEFAULT }))
        }
    }

    /** [name] is one of those in [WebSearch]. */
    fun setSearchKey(name: String, key: String?) {
        secrets[name] = key
    }

    val goals: StateFlow<List<Goal>> = goalStore.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val activeGoal: StateFlow<ActiveGoal?> = goalRunner.active
    val approval: StateFlow<PendingApproval?> =
        combine(goalRunner.active, runners.local.approvals.pending) { goal, local ->
            val calls = goal?.steps.orEmpty().flatMap { it.calls }.map { it.id }
            listOfNotNull(local).find { it.call.id in calls }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun decide(callId: String, answer: Approval) = runners.all.map { it.approvals }.filter { it.pending.value == approval.value }.forEach { it.decide(callId, answer) }

    // These must not be cut off when the page closes.
    fun addGoal(objective: String, repeatMinutes: Long?) = appScope.launch { goalStore.add(objective, repeatMinutes) }
    fun runGoal(goal: Goal) = appScope.launch { goalStore.runNow(goal.id) }
    fun answerGoal(goal: Goal, text: String) = appScope.launch { goalStore.answer(goal.id, text) }

    val files: StateFlow<List<LibraryFile>> = search.files.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _reading = MutableStateFlow(0)

    /** How many documents are still being read. */
    val reading: StateFlow<Int> = _reading.asStateFlow()
    private val _libraryError = MutableStateFlow<String?>(null)
    val libraryError: StateFlow<String?> = _libraryError.asStateFlow()

    fun addFiles(uris: List<Uri>) {
        _libraryError.value = null
        _reading.update { it + uris.size }
        appScope.launch {
            for (uri in uris) {
                try {
                    library.add(uri)
                } catch (e: AttachmentException) {
                    Problems.add("Your files", e.message.orEmpty(), e)
                    _libraryError.value = e.message
                } finally {
                    _reading.update { it - 1 }
                }
            }
        }
    }

    fun deleteFile(file: LibraryFile) = appScope.launch { search.delete(file) }

    fun pauseGoal(goal: Goal) {
        if (activeGoal.value?.id == goal.id) goalRunner.pause() else appScope.launch { goalStore.pause(goal.id) }
    }

    fun deleteGoal(goal: Goal) {
        if (activeGoal.value?.id == goal.id) goalRunner.pause()
        appScope.launch { goalStore.delete(goal.id) }
    }

    fun signIn(server: McpServer) = servers.signIn(server)

    val skills: StateFlow<List<Skill>> = skillStore.skills

    /** Names of secrets that are set. */
    val secretNames: StateFlow<Set<String>> = secrets.names
    private val _adding = MutableStateFlow<SkillAdding?>(null)
    val adding: StateFlow<SkillAdding?> = _adding.asStateFlow()

    init {
        viewModelScope.launch { skillStore.refresh() }
    }

    fun downloadSkill(address: String) = addSkill { skillStore.download(address) }
    fun importSkill(folder: Uri) = addSkill { skillStore.import(folder) }

    private fun addSkill(add: suspend () -> Skill) {
        if (_adding.value is SkillAdding.Working) return
        _adding.value = SkillAdding.Working
        viewModelScope.launch {
            _adding.value = try {
                SkillAdding.Done(add())
            } catch (e: SkillException) {
                Problems.add("Skill", e.message.orEmpty(), e)
                SkillAdding.Failed(e.message.orEmpty())
            }
        }
    }

    fun closeAdding() {
        _adding.value = null
    }

    fun setSkillSecret(skill: Skill, secret: String?) {
        secrets[skill.secret] = secret
    }

    fun deleteSkill(skill: Skill) {
        secrets[skill.secret] = null
        viewModelScope.launch {
            settings.changeAgent { it.copy(alwaysAllowed = it.alwaysAllowed - "run_js/${skill.id}", disabledSkills = it.disabledSkills - skill.id) }
            skillStore.delete(skill)
        }
    }

    fun refreshShizuku() = shell.refresh()
    fun askShizuku() = shell.requestPermission()
    fun openShizuku(): Boolean = shell.openApp()

    fun headersOf(server: McpServer): Map<String, String> = servers.headersOf(server)
    fun remove(server: McpServer) = servers.remove(server)

    fun refresh(server: McpServer) {
        viewModelScope.launch { servers.refresh(server) }
    }

    /** Adds a server when [old] is null. */
    fun save(old: McpServer?, name: String, url: String, headers: Map<String, String>) =
        if (old == null) servers.add(name, url, headers) else servers.change(old, name, url, headers)
}

sealed interface Trial {
    data object Running : Trial
    data class Done(val text: String) : Trial
}
