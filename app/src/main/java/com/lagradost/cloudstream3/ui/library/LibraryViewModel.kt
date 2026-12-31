package com.lagradost.cloudstream3.ui.library

import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.throwAbleToResource
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ListSorting(@StringRes val stringRes: Int) {
    Query(R.string.none),
    RatingHigh(R.string.sort_rating_desc),
    RatingLow(R.string.sort_rating_asc),
    UpdatedNew(R.string.sort_updated_new),
    UpdatedOld(R.string.sort_updated_old),
    AlphabeticalA(R.string.sort_alphabetical_a),
    AlphabeticalZ(R.string.sort_alphabetical_z),
    ReleaseDateNew(R.string.sort_release_date_new),
    ReleaseDateOld(R.string.sort_release_date_old),
}

const val LAST_SYNC_API_KEY = "last_sync_api"

class LibraryViewModel : ViewModel() {
    fun switchPage(page: Int) {
        _currentPage.postValue(page)
    }

    private val _currentPage: MutableLiveData<Int> = MutableLiveData(0)
    val currentPage: LiveData<Int> = _currentPage

    companion object {
        @Volatile private var cachedPhonePages: List<SyncAPI.Page>? = null
        @Volatile private var cachedPhoneAccount: String? = null
        @Volatile private var cachedPhoneRepoName: String? = null
    }

    private val _pages: MutableLiveData<Resource<List<SyncAPI.Page>>> = MutableLiveData(
        if (isLayout(PHONE) && cachedPhonePages != null && cachedPhoneAccount == currentAccount)
            Resource.Success(cachedPhonePages!!)
        else null
    )
    val pages: LiveData<Resource<List<SyncAPI.Page>>> = _pages

    private val _currentApiName: MutableLiveData<String> = MutableLiveData("")
    val currentApiName: LiveData<String> = _currentApiName

    private val availableSyncApis
        get() = AccountManager.syncApis.filter { it.isAvailable }

    var currentSyncApi = availableSyncApis.let { allApis ->
        val lastSelection = getKey<String>("$currentAccount/$LAST_SYNC_API_KEY")
        availableSyncApis.firstOrNull { it.name == lastSelection } ?: allApis.firstOrNull()
    }
        private set(value) {
            field = value
            setKey("$currentAccount/$LAST_SYNC_API_KEY", field?.name)
        }

    val availableApiNames: List<String>
        get() = availableSyncApis.map { it.name }

    var sortingMethods = emptyList<ListSorting>()
        private set

    var currentSortingMethod: ListSorting? = sortingMethods.firstOrNull()
        private set

    fun switchList(name: String) {
        currentSyncApi = availableSyncApis[availableApiNames.indexOf(name)]
        _currentApiName.postValue(currentSyncApi?.name)
        reloadPages(true, switched = true)
    }

    fun sort(method: ListSorting, query: String? = null) = ioSafe {
        val value = _pages.value ?: return@ioSafe
        if (value is Resource.Success) {
            sort(method, query, value.value)
        }
    }

    private fun sort(method: ListSorting, query: String? = null, items: List<SyncAPI.Page>) {
        currentSortingMethod = method
        DataStoreHelper.librarySortingMode = method.ordinal

        items.forEach { page ->
            page.sort(method, query)
        }
        _pages.postValue(Resource.Success(items))
    }

    fun reloadPages(forceReload: Boolean) = reloadPages(forceReload, switched = false)

    /** @param switched The old lists belong to something else */
    private fun reloadPages(forceReload: Boolean, switched: Boolean) {
        if (isLayout(PHONE)) return reloadPhone(forceReload, switched)
        // Only skip loading if its not forced and pages is not empty
        if (!forceReload && (pages.value as? Resource.Success)?.value?.isNotEmpty() == true &&
            currentSyncApi?.requireLibraryRefresh != true
        ) return

        isLoading = true
        ioSafe {
            currentSyncApi?.let { repo ->
                _currentApiName.postValue(repo.name)
                // What is there stays until the new lists are
                if (switched || !isLayout(PHONE) || _pages.value !is Resource.Success)
                    _pages.postValue(Resource.Loading())
                val libraryResource = repo.library()
                val err = libraryResource.exceptionOrNull()
                if (err != null) {
                    _pages.postValue(throwAbleToResource(err))
                    return@let
                }
                val library = libraryResource.getOrNull()
                if (library == null) {
                    _pages.postValue(Resource.Failure(false, "Unable to fetch library"))
                    return@let
                }

                sortingMethods = library.supportedListSorting.toList()
                repo.requireLibraryRefresh = false

                val pages = library.allLibraryLists.map {
                    SyncAPI.Page(
                        it.name,
                        it.items
                    )
                }

                val desiredSortingMethod =
                    ListSorting.entries.getOrNull(DataStoreHelper.librarySortingMode)
                if (desiredSortingMethod != null && library.supportedListSorting.contains(
                        desiredSortingMethod
                    )
                ) {
                    sort(desiredSortingMethod, null, pages)
                } else {
                    // null query = no sorting
                    sort(ListSorting.Query, null, pages)
                }
            }
            // After the lists have arrived there
            main { isLoading = false }
        }
    }


    private val loadLock = Any()
    private var phoneRunning = false
    private var rerun = false
    private var rerunSwitched = false

    /** One load at a time, opening the library while it is being prepared waits for the same load */
    private fun reloadPhone(forceReload: Boolean, switched: Boolean) {
        synchronized(loadLock) {
            if (phoneRunning) {
                if (forceReload) {
                    rerun = true
                    if (switched) rerunSwitched = true
                }
                return
            }
            if (!forceReload && (pages.value as? Resource.Success)?.value?.isNotEmpty() == true &&
                currentSyncApi?.requireLibraryRefresh != true
            ) return
            phoneRunning = true
            isLoading = true
        }

        ioSafe {
            var showSwitch = switched
            var finished = false
            try {
                while (true) {
                    val repo = currentSyncApi
                    val account = currentAccount
                    if (repo != null) {
                        repo.requireLibraryRefresh = false
                        var success = false
                        try {
                            val libraryResource = repo.library()
                            val library = libraryResource.getOrNull()
                            // Prepare the sorted lists away from the main thread
                            val preparedMethod = library?.let {
                                val desired = ListSorting.entries.getOrNull(DataStoreHelper.librarySortingMode)
                                if (desired != null && it.supportedListSorting.contains(desired))
                                    desired else ListSorting.Query
                            } ?: ListSorting.Query
                            val preparedPages = library?.allLibraryLists?.map {
                                SyncAPI.Page(it.name, it.items).also { page -> page.sort(preparedMethod) }
                            }
                            withContext(Dispatchers.Main) {
                                if (repo === currentSyncApi && _currentApiName.value != repo.name)
                                    _currentApiName.value = repo.name

                                val stale = repo !== currentSyncApi || account != currentAccount ||
                                        synchronized(loadLock) { rerunSwitched }
                                if (!stale) {
                                    if (library == null) {
                                        val err = libraryResource.exceptionOrNull()
                                        _pages.value = if (err != null) throwAbleToResource(err)
                                        else Resource.Failure(false, "Unable to fetch library")
                                    } else {
                                        success = true
                                        sortingMethods = library.supportedListSorting.toList()
                                        val method = preparedMethod
                                        val next = checkNotNull(preparedPages)
                                        currentSortingMethod = method
                                        if (DataStoreHelper.librarySortingMode != method.ordinal)
                                            DataStoreHelper.librarySortingMode = method.ordinal
                                        val old = (_pages.value as? Resource.Success)?.value
                                        val same = !showSwitch && old != null &&
                                                loadedAccount == account && loadedRepo === repo &&
                                                old.size == next.size && old.indices.all { index ->
                                            old[index].title == next[index].title &&
                                                    old[index].items == next[index].items
                                        }
                                        loadedAccount = account
                                        loadedRepo = repo
                                        cachedPhoneAccount = account
                                        cachedPhoneRepoName = repo.name
                                        cachedPhonePages = next
                                        if (!same) _pages.value = Resource.Success(next)
                                    }
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            com.lagradost.cloudstream3.mvvm.logError(e)
                        } finally {
                            if (!success) repo.requireLibraryRefresh = true
                        }
                    }

                    val again = synchronized(loadLock) {
                        val accountChanged = repo != null && account != currentAccount
                        if (rerun || accountChanged) {
                            showSwitch = rerunSwitched || accountChanged
                            rerun = false
                            rerunSwitched = false
                            true
                        } else {
                            phoneRunning = false
                            isLoading = false
                            finished = true
                            false
                        }
                    }
                    if (!again) break
                }
            } finally {
                if (!finished) synchronized(loadLock) {
                    phoneRunning = false
                    isLoading = false
                    rerun = false
                    rerunSwitched = false
                }
            }
        }
    }

    private var loadedAccount: String? = null
    private var loadedRepo: com.lagradost.cloudstream3.syncproviders.SyncRepo? = null

    /** The lists are on their way */
    @Volatile
    var isLoading = false
        private set

    private fun reloadAll(forceReload: Boolean) = reloadPages(forceReload)

    init {
        MainActivity.reloadLibraryEvent += ::reloadAll
    }

    override fun onCleared() {
        MainActivity.reloadLibraryEvent -= ::reloadAll
        super.onCleared()
    }
}
