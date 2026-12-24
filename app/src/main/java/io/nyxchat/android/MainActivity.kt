package io.nyxchat.android

import android.app.Application
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm by viewModels<Workspace>()
    private val app get() = application as NyxApp
    internal val draftPicker = DraftPicker(this) { vm.imports }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        vm.enter(savedInstanceState) { route(intent) }
        setContent { DocumentPicker(vm) { Root(vm) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        vm.saveRoute(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
    }

    private fun route(intent: Intent) {
        if (intent.action == "io.nyxchat.android.OPEN_TERMINAL") {
            if (vm.page != Page.TERMINAL) vm.openTerminal()
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            val address = intent.dataString
            intent.data = null
            if (address != null && address.startsWith("io.nyxchat.android://oauth/mcp/")) app.mcpSignIn.receive(address)
            return
        }
        intent.getStringExtra("chat")?.let { vm.openId(it) }
    }

    override fun onStart() { super.onStart(); app.visibility(true) }
    override fun onResume() { super.onResume(); app.visibility(true) }
    override fun onStop() {
        if (!isChangingConfigurations) app.visibility(false)
        super.onStop()
    }
}

enum class Page {
    CHAT,
    HISTORY,
    SETTINGS,
    PREFERENCES,
    BACKUP,
    STORAGE,
    WORK,
    TERMINAL,
    ABOUT,
    STATS,
    WEB,
    TOOLS,
    MEMORY,
    APPEARANCE,
    DEFAULT_MODEL,
    PROVIDERS,
    PROVIDER_DETAIL,
    ASSISTANTS,
    ASSISTANT_DETAIL,
}

private class ChatRoute(
    val id: String,
    val assistant: String? = null,
    val anchor: String? = null,
    val end: Boolean = false,
)

class Workspace(application: Application) : AndroidViewModel(application) {
    val app = application as NyxApp
    internal val backupActions = BackupActions(this)
    internal val saves = SaveSession()
    internal val imports = DraftImports(this)
    internal val terminalTabs by lazy { TerminalTabs(app.terminal, viewModelScope) }
    val engine = app.engine
    val dao = engine.dao
    var memoryOwner by mutableStateOf("main")
    var toolOwner by mutableStateOf("main")
    private var toolReturn = Page.SETTINGS
    var toolTab = 0
    var pickingExtensions by mutableStateOf(false)
        private set
    fun openTools(owner: String, tab: Int = 0, picking: Boolean = false) {
        pickingExtensions = picking
        toolTab = tab
        toolOwner = owner
        toolReturn = page
        page = Page.TOOLS
    }
    private var terminalReturn = Page.CHAT
    fun openTerminal() {
        terminalReturn = page
        page = Page.TERMINAL
    }
    private var workReturn = Page.CHAT
    internal var workForm: WorkForm? = null
    var startBrowser = false
        private set
    fun openWork(browse: Boolean = false) {
        workForm = null
        workReturn = page
        startBrowser = browse
        page = Page.WORK
    }
    private var webReturn = Page.SETTINGS
    fun openWeb() {
        webReturn = page
        page = Page.WEB
    }
    private var memoryReturn = Page.SETTINGS
    fun memories(owner: String) {
        memoryReturn = page
        memoryOwner = owner
        page = Page.MEMORY
    }
    private var appearanceReturn = Page.PREFERENCES
    fun openAppearance() {
        appearanceReturn = page
        page = Page.APPEARANCE
    }
    var page by mutableStateOf(Page.CHAT)
    var initial by mutableStateOf(Chat(assistant = "main"))
    var focus by mutableStateOf<String?>(null)
    var focusRequest by mutableIntStateOf(0)
        private set

    var focusEnd by mutableStateOf(false)
        private set

    fun locate(message: String?, end: Boolean = false) {
        focusEnd = end
        focus = message
        focusRequest++
    }
    var editingProviderId by mutableStateOf<String?>(null)
    var editingAssistantId by mutableStateOf<String?>(null)

    val assistants = dao.assistants().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val models = dao.models().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val providers = dao.providers().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val options = app.prefs.values.stateIn(viewModelScope, SharingStarted.Eagerly, Options())

    fun open(chat: Chat, message: String? = null, end: Boolean = false) {
        pendingRoute = null
        if (initial.id != chat.id) imports.reviewed()
        if (initial.id != chat.id || initial.assistant != chat.assistant) engine.phone.revoke()
        initial = chat
        locate(message, end)
        page = Page.CHAT
    }

    override fun onCleared() {
        engine.phone.revoke()
        backupActions.pending?.close()
    }

    var approvalRoute by mutableIntStateOf(0)
        private set

    private var entered = false
    private var pendingRoute by mutableStateOf<ChatRoute?>(null)
    internal val restoring get() = pendingRoute?.assistant != null

    // A retained Workspace already knows about navigation after the last saved snapshot.
    internal fun enter(saved: Bundle?, freshLaunch: () -> Unit) {
        if (entered) return
        entered = true
        if (saved == null) return freshLaunch()
        imports.restore(saved)
        val id = saved.getString("nyx.chat") ?: return
        resolve(ChatRoute(id, saved.getString("nyx.owner"), saved.getString("nyx.anchor"), saved.getBoolean("nyx.end")))
    }

    internal fun saveRoute(out: Bundle) {
        imports.save(out)
        val route = pendingRoute ?: ChatRoute(initial.id, initial.assistant, focus, focusEnd)
        out.putString("nyx.chat", route.id)
        out.putString("nyx.owner", route.assistant)
        out.putString("nyx.anchor", route.anchor)
        out.putBoolean("nyx.end", route.end)
    }

    fun openId(id: String) {
        if (backupActions.busy != null || backupActions.pending != null) return
        resolve(ChatRoute(id))
    }

    private fun resolve(route: ChatRoute) {
        pendingRoute = route
        val previous = initial
        val from = page
        // Defer even a fast local lookup until this navigation event is complete.
        // Main.immediate can otherwise publish a superseded route synchronously.
        viewModelScope.launch(Dispatchers.Main) {
            try {
                if (pendingRoute !== route) return@launch
                engine.ready.first { it }
                val (chat, anchor) = withContext(engine.serial) {
                    val stored = dao.chat(route.id)
                    val owner = route.assistant
                    val target = stored ?: owner?.let {
                        Chat(assistant = if (dao.assistant(it) != null) it else "main")
                    }
                    target to route.anchor?.takeIf { stored != null && dao.message(it)?.chat == stored.id }
                }
                if (pendingRoute !== route || previous !== initial || page != from || chat == null) return@launch
                if (backupActions.busy != null || backupActions.pending != null) return@launch
                if (route.assistant == null) approvalRoute++
                open(chat, anchor, route.end && anchor != null)
            } catch (error: android.database.sqlite.SQLiteException) {
                if (pendingRoute === route) app.report("无法读取会话，请从历史中重试")
            } finally {
                if (pendingRoute === route) pendingRoute = null
            }
        }
    }

    fun newChat(owner: String = initial.assistant) = open(Chat(assistant = owner))

    var historySelection: Pair<String, String>? = null
        private set

    fun openHistory(selected: Chat? = null) {
        historySelection = selected?.let { it.id to it.assistant }
        page = Page.HISTORY
    }

    var providerDraft: Provider? = null
        private set

    fun openProvider(providerId: String?, draft: Provider? = null) {
        providerDraft = draft
        editingProviderId = providerId
        page = Page.PROVIDER_DETAIL
    }

    fun openAssistant(assistantId: String) {
        editingAssistantId = assistantId
        page = Page.ASSISTANT_DETAIL
    }

    fun navigateBack() {
        page = when (page) {
            Page.PROVIDER_DETAIL -> Page.PROVIDERS
            Page.PROVIDERS -> Page.SETTINGS
            Page.ASSISTANT_DETAIL -> Page.ASSISTANTS
            Page.ASSISTANTS -> Page.SETTINGS
            Page.TOOLS -> toolReturn
            Page.WEB -> webReturn
            Page.MEMORY -> memoryReturn
            Page.APPEARANCE -> appearanceReturn
            Page.TERMINAL -> terminalReturn
            Page.WORK -> workReturn
            Page.STORAGE -> Page.BACKUP
            Page.ABOUT, Page.STATS, Page.BACKUP, Page.PREFERENCES -> Page.SETTINGS
            Page.DEFAULT_MODEL -> Page.SETTINGS
            Page.HISTORY, Page.SETTINGS -> Page.CHAT
            Page.CHAT -> Page.CHAT
        }
    }
}

private fun Page.depth(appearanceFrom: Page): Int = when (this) {
    Page.CHAT -> 0
    Page.HISTORY, Page.SETTINGS -> 1
    Page.PREFERENCES, Page.BACKUP, Page.WORK, Page.TERMINAL, Page.ABOUT,
    Page.STATS, Page.WEB, Page.TOOLS, Page.MEMORY, Page.DEFAULT_MODEL,
    Page.PROVIDERS, Page.ASSISTANTS -> 2
    Page.APPEARANCE -> if (appearanceFrom == Page.SETTINGS) 2 else 3
    Page.PROVIDER_DETAIL, Page.ASSISTANT_DETAIL, Page.STORAGE -> 3
}

@Composable
fun Root(vm: Workspace) {
    val o by vm.options.collectAsState()
    val dark = o.theme == 2 || (o.theme == 0 && isSystemInDarkTheme())
    val activity = LocalActivity.current as? ComponentActivity
    DisposableEffect(dark, activity) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        )
        onDispose {}
    }

    NyxTheme(dark = dark) {
        val ready by vm.engine.ready.collectAsState()
        val owners by vm.assistants.collectAsState()
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            if (!ready || owners.isEmpty() || vm.restoring) {
                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Surface
            }
            LaunchedEffect(Unit) {
                vm.app.updater.checkOnLaunch()
            }
            UpdateDialog(vm.app.updater)
            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
            val drawerState = key(vm.approvalRoute) { rememberDrawerState(DrawerValue.Closed) }
            LaunchedEffect(drawerState.isOpen) {
                if (drawerState.isOpen) focusManager.clearFocus()
            }
            val scope = rememberCoroutineScope()
            BackHandler(enabled = vm.page != Page.CHAT || drawerState.isOpen) {
                if (drawerState.isOpen) scope.launch { drawerState.close() }
                else vm.navigateBack()
            }
            ModalNavigationDrawer(
                drawerState = drawerState,
                gesturesEnabled = vm.page == Page.CHAT,
                drawerContent = {
                    DrawerContent(
                        vm = vm,
                        open = drawerState.isOpen,
                        closeDrawer = {
                            focusManager.clearFocus()
                            scope.launch { drawerState.close() }
                        },
                    )
                },
            ) {
                NyxAmbientBackground(Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    AnimatedContent(
                        targetState = vm.page,
                        label = "page_transition",
                        transitionSpec = {
                            val forward = targetState.depth(Page.PREFERENCES) >= initialState.depth(Page.PREFERENCES)
                            val direction = if (forward) 1 else -1
                            val slide = tween<androidx.compose.ui.unit.IntOffset>(230, easing = FastOutSlowInEasing)
                            (slideInHorizontally(slide) { direction * it / 9 } + fadeIn(tween(170))) togetherWith
                                (slideOutHorizontally(slide) { -direction * it / 14 } + fadeOut(tween(120)))
                        },
                    ) { currentPage ->
                        when (currentPage) {
                            Page.CHAT -> key(vm.initial.id) {
                                ChatScreen(vm = vm, onOpenDrawer = { scope.launch { drawerState.open() } })
                            }
                            Page.HISTORY -> HistoryContent(vm, open = true, fullPage = true) {}
                            Page.SETTINGS -> Settings(vm)
                            Page.MEMORY -> MemoryScreen(vm)
                            Page.TOOLS -> ToolSettings(vm)
                            Page.WEB -> WebSettings(vm)
                            Page.STATS -> StatsScreen(vm)
                            Page.APPEARANCE -> AppearanceScreen(vm)
                            Page.BACKUP -> BackupScreen(vm)
                            Page.TERMINAL -> TerminalScreen(vm)
                            Page.WORK -> WorkScreen(vm)
                            Page.STORAGE -> StorageScreen(vm)
                            Page.ABOUT -> AboutScreen(vm)
                            Page.PREFERENCES -> PreferencesScreen(vm)
                            Page.DEFAULT_MODEL -> DefaultModelScreen(vm)
                            Page.PROVIDERS -> ProvidersListScreen(vm)
                            Page.PROVIDER_DETAIL -> ProviderDetailScreen(vm)
                            Page.ASSISTANTS -> AssistantsListScreen(vm)
                            Page.ASSISTANT_DETAIL -> AssistantDetailScreen(vm)
                        }
                    }
                }
            }
        }
    }
}


