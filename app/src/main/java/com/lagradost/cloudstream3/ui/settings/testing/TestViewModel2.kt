package com.lagradost.cloudstream3.ui.settings.testing

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.ui.search.siteTitle
import com.lagradost.cloudstream3.utils.PlusSettings
import com.lagradost.cloudstream3.utils.TestingUtils.Problem
import com.lagradost.cloudstream3.utils.TestingUtils.TestResultProvider
import com.lagradost.cloudstream3.utils.TestingUtils.runSingleProviderTest
import com.lagradost.cloudstream3.utils.pluginDispatcher
import com.lagradost.cloudstream4.state.ActionHandler
import com.lagradost.cloudstream4.state.DefaultStateContainer
import com.lagradost.cloudstream4.state.DerivedState
import com.lagradost.cloudstream4.state.FilterByQuery
import com.lagradost.cloudstream4.state.Log
import com.lagradost.cloudstream4.state.LogItem
import com.lagradost.cloudstream4.state.LogLevel
import com.lagradost.cloudstream4.state.MultiActiveQuery
import com.lagradost.cloudstream4.state.SearchableDataState
import com.lagradost.cloudstream4.state.SortByName
import com.lagradost.cloudstream4.state.StateContainer
import com.lagradost.cloudstream4.state.UniqueItem
import com.lagradost.cloudstream4.state.edit
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

@Immutable
data class ImmutableTestResult(
    val name: String,
    val language: String,
    val plugin: String?,
    override val uuid: Uuid,
    val log: PersistentList<LogItem> = persistentListOf(),
    val highestLogLevel: LogLevel = LogLevel.Verbose,
    val isLoading: Boolean = false,
    /** Others are tested first */
    val isWaiting: Boolean = false,
    val result: TestResultProvider? = null,
) : UniqueItem {
    fun addMessage(message: LogItem): ImmutableTestResult {
        val lastMessage = log.lastOrNull()

        /** If we have a very similar message at almost the same time,
         * then append it instead of adding a new message*/
        if (lastMessage != null
            && lastMessage.level == message.level
            && lastMessage.tag == message.tag
            && (message.date - lastMessage.date) < 100.milliseconds
        ) {
            return copy(
                log = log.replacingAt(log.lastIndex, lastMessage.copy(
                    message = lastMessage.message + "\n" + message.message,
                    date = message.date
                ))
            )
        }

        return copy(log = log.adding(message))
    }
}

@Immutable
data class FilterTestResults(
    val searchFilter: FilterByQuery<ImmutableTestResult> = FilterByQuery(query = "") { it.name },
    val levelFilter: PersistentSet<LogLevel> = LogLevel.entries.toPersistentSet(),
) : Function1<ImmutableTestResult, Boolean> {
    override fun invoke(result: ImmutableTestResult): Boolean =
        levelFilter.contains(result.highestLogLevel) && searchFilter(result)

    fun setQuery(newQuery: String): FilterTestResults {
        return copy(searchFilter = searchFilter.update(newQuery))
    }

    fun setLevel(newLevel: PersistentSet<LogLevel>): FilterTestResults {
        return copy(levelFilter = newLevel)
    }
}

/** Failed providers first, then providers still being tested, then working ones */
@Immutable
class SortProviderTests : Comparator<ImmutableTestResult> {
    private val names = SortByName<ImmutableTestResult> { siteTitle(it.name) }

    private fun rank(item: ImmutableTestResult): Int = when {
        item.result?.success == false -> 0
        item.isLoading -> 1
        item.result == null -> 2
        else -> 3
    }

    override fun compare(a: ImmutableTestResult?, b: ImmutableTestResult?): Int {
        if (a === b) return 0
        if (a == null) return -1
        if (b == null) return 1
        val order = rank(a).compareTo(rank(b))
        return if (order != 0) order else names.compare(a, b)
    }
}

@Immutable
data class DerivedTestState(
    val highestLogLevelCount: PersistentMap<LogLevel, Int> = zero
) : DerivedState<DerivedTestState, ImmutableTestResult> {
    companion object {
        val zero = LogLevel.entries.associateWith { 0 }.toPersistentMap()
    }

    override fun clearing(): DerivedTestState = DerivedTestState()
    override fun adding(value: ImmutableTestResult): DerivedTestState =
        copy(highestLogLevelCount = highestLogLevelCount.edit(value.highestLogLevel) { plus(1) })

    override fun removing(value: ImmutableTestResult): DerivedTestState =
        copy(highestLogLevelCount = highestLogLevelCount.edit(value.highestLogLevel) { minus(1) })
}


/**
 * To avoid issues with the uniqueness of a MainAPI, we use an Uuid to refer to each MainAPI
 * */
@Immutable
data class TestState(
    val sorting: SortProviderTests = SortProviderTests(),
    val filtering: FilterTestResults = FilterTestResults(),
    val items: SearchableDataState<Uuid, ImmutableTestResult, DerivedTestState> = SearchableDataState.from(
        state = DerivedTestState(),
        data = persistentMapOf(),
        sortedBy = sorting,
        filteredBy = filtering
    ),
    val activeQueries: Int = 0,
    /** How many are tested at the same time */
    val atOnce: Int = PlusSettings.testsAtOnce,
    val internalApis: PersistentMap<Uuid, MainAPI> = persistentMapOf(),
) {
    val total: Int = internalApis.size
}


@Immutable
sealed class TestAction {
    object Start : TestAction()
    object Cancel : TestAction()
    data class SetAtOnce(val count: Int) : TestAction()
    data class Init(val apis: List<MainAPI>) : TestAction()
    data class StartSingle(val uuid: Uuid) : TestAction()
    data class ClearSingle(val uuid: Uuid) : TestAction()
    data class CancelSingle(val uuid: Uuid) : TestAction()
    data class Search(val query: String) : TestAction()
    data class SetLevel(val level: PersistentSet<LogLevel>) : TestAction()
}

class TestViewModel2 : ViewModel(), StateContainer<TestState> by DefaultStateContainer(TestState()),
    ActionHandler<TestAction> {
    private val dispatcher = MultiActiveQuery<Uuid>(pluginDispatcher)

    /** All of them at the same time need more memory than most phones have */
    private val running = MutableStateFlow(0)
    private val queue = Mutex()

    /** Also right when the number is changed while the tests run */
    private suspend fun <T> inPlace(block: suspend () -> T): T {
        queue.withLock {
            combine(running, state) { count, state -> count < state.atOnce }.first { it }
            running.update { it + 1 }
        }
        try {
            return block()
        } finally {
            running.update { it - 1 }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 90_000L

        val TestResultProvider.level
            get() = when {
                !success -> LogLevel.Error
                problem != null -> LogLevel.Warning
                else -> LogLevel.Info
            }
    }

    override fun onAction(action: TestAction) {
        when (action) {
            TestAction.Cancel -> {
                viewModelScope.launch(Dispatchers.IO) {
                    dispatcher.cancelAll()
                    PluginTestStore.cancel()
                }
            }

            is TestAction.SetAtOnce -> {
                PlusSettings.testsAtOnce = action.count
                updateState { copy(atOnce = action.count) }
            }

            TestAction.Start -> {
                viewModelScope.launch(Dispatchers.IO) {
                    runAll()
                }
            }

            is TestAction.StartSingle -> {
                viewModelScope.launch {
                    runSingleTest(action.uuid)
                }
            }

            is TestAction.CancelSingle -> {
                viewModelScope.launch {
                    dispatcher.cancelOne(action.uuid)
                }
            }

            is TestAction.ClearSingle -> {
                viewModelScope.launch {
                    /** Replace the existing work by cancelling and then clearing */
                    dispatcher.launch(action.uuid) {
                        updateState {
                            copy(items = items.updating(action.uuid) {
                                copy(
                                    log = log.cleared(),
                                    highestLogLevel = LogLevel.Verbose,
                                    result = null
                                )
                            })
                        }
                    }
                }
            }

            is TestAction.Init -> {
                updateState {
                    /** We do a reverse map lookup here to keep the old data and insert new elements */
                    val inverseMap = internalApis.map { entry -> entry.value to entry.key }.toMap()

                    val newInternalApis =
                        /** Make sure it is distinct to avoid possible runtime crashes */
                        action.apis.distinct()
                            /** Keep the old uuid if it exists */
                            .associateBy { api -> inverseMap[api] ?: Uuid.random() }
                            .toPersistentMap()

                    /** By default, they are idle, but we also keep the old data */
                    val newData = (newInternalApis.mapValues { entry ->
                        // val pluginInstance = (entry.value.sourcePlugin?.let { PluginManager.plugins[it] } as? Plugin)?.filename
                        // There is no way to get the icon without a get request...
                        ImmutableTestResult(
                            language = entry.value.lang,
                            name = entry.value.name,
                            plugin = null, // The readable plugin name is wonky af to get
                            uuid = entry.key,
                        )
                    } + items.data).toPersistentMap()

                    val map = LogLevel.entries.associateWith { 0 }.toMutableMap()
                    for (entry in newData) {
                        map[entry.value.highestLogLevel] = map[entry.value.highestLogLevel]!! + 1
                    }

                    copy(
                        internalApis = newInternalApis,
                        items = items.setTo(newData),
                    )
                }
                viewModelScope.launch(Dispatchers.IO) { restore() }
            }

            is TestAction.Search -> {
                updateState {
                    val newFiltering = filtering.setQuery(action.query)
                    copy(filtering = newFiltering, items = items.filteringBy(newFiltering))
                }
            }

            is TestAction.SetLevel -> {
                updateState {
                    val newFiltering = filtering.setLevel(action.level)
                    copy(filtering = newFiltering, items = items.filteringBy(newFiltering))
                }
            }
        }
    }

    private suspend fun runAll() {
        val apis = state.value.items.sorted
        val internalApis = state.value.internalApis
        PluginTestStore.start(apis.mapNotNull { internalApis[it]?.name })
        for (api in apis) setResult(api, null)
        for (api in apis) runSingleTest(api)
    }

    private fun setResult(uuid: Uuid, result: TestResultProvider?) {
        updateState {
            copy(items = items.updating(uuid) {
                copy(
                    log = persistentListOf(),
                    highestLogLevel = result?.level ?: LogLevel.Verbose,
                    result = result
                )
            })
        }
    }

    /** Shows the results from before the app was closed, and continues with the rest */
    private suspend fun restore() {
        val old = state.value
        if (old.activeQueries > 0) return
        val canContinue = PluginTestStore.isRecent
        val unfinished = ArrayList<Pair<Uuid, Int>>()
        for ((uuid, api) in old.internalApis) {
            if (old.items.data[uuid]?.result != null) continue
            val entry = PluginTestStore[api.name] ?: continue
            when {
                entry.success != null -> setResult(
                    uuid, TestResultProvider(
                        entry.success, entry.message?.let { Exception(it) },
                        Problem.entries.firstOrNull { it.name == entry.problem },
                        entry.seconds, entry.time
                    )
                )

                !canContinue -> continue

                entry.attempts >= PluginTestStore.MAX_ATTEMPTS -> {
                    val result = TestResultProvider(false, null, Problem.CLOSED)
                    PluginTestStore.finished(api.name, result)
                    setResult(uuid, result)
                }

                else -> unfinished += uuid to entry.attempts
            }
        }
        // Those that could be the reason come last
        for ((uuid, _) in unfinished.sortedBy { it.second }) runSingleTest(uuid)
    }

    private suspend fun runSingleTest(uuid: Uuid) {
        val internalApi = state.value.internalApis[uuid] ?: return

        dispatcher.launch(uuid) {
            updateState {
                copy(
                    activeQueries = activeQueries + 1,
                    items = items.updating(uuid) { copy(isWaiting = true) }
                )
            }
            try {
                inPlace { test(uuid, internalApi) }
            } finally {
                // Also if it was stopped, otherwise it could never be started again
                updateState {
                    copy(
                        activeQueries = activeQueries - 1,
                        items = items.updating(uuid) { copy(isWaiting = false, isLoading = false) }
                    )
                }
            }
        }
    }

    private suspend fun test(uuid: Uuid, api: MainAPI) {
        PluginTestStore.started(api.name)
        updateState {
            copy(items = items.updating(uuid) {
                copy(
                    isWaiting = false,
                    isLoading = true,
                    log = persistentListOf(),
                    highestLogLevel = LogLevel.Verbose,
                    result = null,
                )
            })
        }

        val logger = object : Log {
            override fun log(item: LogItem) {
                updateState {
                    copy(items = items.updating(uuid) {
                        addMessage(item)
                    })
                }
            }
        }

        // One that never answers must not stop the rest
        val result = withTimeoutOrNull(TIMEOUT_MS) {
            runSingleProviderTest(api, logger)
        } ?: TestResultProvider(false, null, Problem.TIMEOUT, (TIMEOUT_MS / 1000).toInt())
        currentCoroutineContext().ensureActive()

        updateState {
            copy(items = items.updating(uuid) {
                /** Only set the level when done to prevent items from sorting directly */
                copy(isLoading = false, result = result, highestLogLevel = result.level)
            })
        }
        val logs = state.value.items.data[uuid]?.log.orEmpty()
        val diagnostic = if (!result.success) {
            com.lagradost.cloudstream4.state.LogLevel.entries.let {
                logs.filter {
                    it.level == LogLevel.Fatal || it.level == LogLevel.Error || it.level == LogLevel.Warning
                }.takeLast(4).joinToString(" | ") { it.tag + ": " + it.message.lineSequence().firstOrNull().orEmpty() }
            }.take(1000)
        } else ""
        if (!result.success && diagnostic.isNotEmpty()) {
            val original = result.exception?.message
            val message = listOfNotNull(original?.takeIf { it.isNotBlank() }, diagnostic)
                .distinct().joinToString(" | ")
            PluginTestStore.finished(
                api.name,
                TestResultProvider(false, Exception(message, result.exception), result.problem, result.seconds, result.time)
            )
        } else PluginTestStore.finished(api.name, result)
    }
}
