package com.lagradost.cloudstream3.ui.download

import android.app.Activity
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.os.Build
import android.text.format.Formatter.formatShortFileSize
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.activityViewModels
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.databinding.FragmentDownloadsBinding
import com.lagradost.cloudstream3.databinding.StreamInputBinding
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup.handleDownloadClick
import com.lagradost.cloudstream3.ui.download.queue.DownloadQueueViewModel
import com.lagradost.cloudstream3.ui.player.BasicLink
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer
import com.lagradost.cloudstream3.ui.player.LinkGenerator
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper.playUri
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLandscape
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen.launchSafe
import com.lagradost.cloudstream3.utils.AppContextUtils.loadResult
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.DOWNLOAD_EPISODE_CACHE
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.setAppBarNoScrollFlagsOnTV
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.GridLayoutManager
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.PlusSettings
import java.net.URI

const val DOWNLOAD_NAVIGATE_TO = "downloadpage"

class DownloadFragment : BaseFragment<FragmentDownloadsBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentDownloadsBinding::inflate)
) {

    private val downloadViewModel: DownloadViewModel by activityViewModels()
    private val downloadQueueViewModel: DownloadQueueViewModel by activityViewModels()
    private var latestHeaders: List<VisualDownloadCached.Header> = emptyList()
    private var searchQuery: String = ""
    private var filterMode: Int = 0 // 0 = All, 1 = Manual, 2 = Auto
    private var filterSource: String? = null

    override val keepsView: Boolean get() = true

    override fun onShownAgain(binding: FragmentDownloadsBinding) {
        context?.let { downloadViewModel.updateHeaderList(it) }
    }

    private fun applyFiltersAndSort(binding: FragmentDownloadsBinding) {
        val sources = latestHeaders.map { it.data.apiName }.filter { it.isNotBlank() }.distinct().sorted()
        if (filterSource != null && filterSource !in sources) filterSource = null
        binding.downloadFilterSource.isVisible = sources.size > 1
        binding.downloadFilterSource.text = filterSource ?: getString(R.string.downloads_filter_all_sources)
        binding.downloadFilterMode.text = when (filterMode) {
            1 -> getString(R.string.downloads_filter_manual)
            2 -> getString(R.string.downloads_filter_auto)
            else -> getString(R.string.downloads_filter_all)
        }
        val autoIds = PlusSettings.autoDownloadedLog.keys
        val q = searchQuery.trim()
        val filtered = latestHeaders.filter { header ->
            val matchesQuery = q.isEmpty() ||
                header.data.name.contains(q, ignoreCase = true) ||
                header.data.apiName.contains(q, ignoreCase = true)
            val isAuto = header.data.id in autoIds
            val matchesMode = when (filterMode) {
                1 -> !isAuto
                2 -> isAuto
                else -> true
            }
            val matchesSource = filterSource == null || header.data.apiName == filterSource
            matchesQuery && matchesMode && matchesSource
        }
        val sorted = when (PlusSettings.downloadsSort) {
            1 -> filtered.sortedBy { it.data.cacheTime }
            2 -> filtered.sortedBy { it.data.name.lowercase() }
            3 -> filtered.sortedByDescending { it.totalBytes }
            else -> filtered.sortedByDescending { it.data.cacheTime }
        }
        (binding.downloadList.adapter as? DownloadAdapter)?.submitList(sorted)
        binding.textNoDownloads.isVisible = sorted.isEmpty()
    }

    private fun View.setLayoutWidth(weight: Long) {
        val param = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            maxOf((weight / 1000000000f), 0.1f) // 100mb
        )
        this.layoutParams = param
    }

    override fun onDestroyView() {
        activity?.detachBackPressedCallback("Downloads")
        super.onDestroyView()
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = isLandscape(),
            padLeft = isLayout(TV or EMULATOR)
        )
    }

    override fun onBindingCreated(binding: FragmentDownloadsBinding) {
        hideKeyboard()
        // The tab is drawn at once. Waiting for its covers held the previous tab on screen.
        binding.downloadAppbar.setAppBarNoScrollFlagsOnTV()
        binding.downloadDeleteAppbar.setAppBarNoScrollFlagsOnTV()

        observe(downloadViewModel.headerCards) { cards ->
            when (cards) {
                is Resource.Success -> {
                    latestHeaders = cards.value
                    context?.applicationContext?.let { appCtx ->
                        val loader = coil3.SingletonImageLoader.get(appCtx)
                        cards.value.take(12).forEach { h ->
                            val url = h.data.poster
                            if (!url.isNullOrBlank()) {
                                loader.enqueue(
                                    coil3.request.ImageRequest.Builder(appCtx)
                                        .data(url)
                                        .build()
                                )
                            }
                        }
                    }
                    applyFiltersAndSort(binding)
                    binding.downloadLoading.isVisible = false
                    binding.downloadList.isVisible = true
                }

                is Resource.Loading -> {
                    if (latestHeaders.isEmpty()) {
                        binding.downloadList.isVisible = true
                        binding.downloadLoading.isVisible = false
                    }
                }

                is Resource.Failure -> {
                    binding.downloadList.isVisible = true
                    binding.downloadLoading.isVisible = false
                }
            }
        }

        // Internal Storage is drawn before the first frame from the last known numbers (or StatFs now),
        // so the shimmer placeholder never flashes in its place
        (DownloadViewModel.lastStorageStats ?: downloadViewModel.storageStatsNow())?.let { stats ->
            val ctx = binding.root.context
            updateStorageInfo(ctx, stats.available, R.string.free_storage, binding.downloadFreeTxt, binding.downloadFree)
            updateStorageInfo(ctx, stats.used, R.string.used_storage, binding.downloadUsedTxt, binding.downloadUsed)
            updateStorageInfo(ctx, stats.downloads, R.string.app_storage, binding.downloadAppTxt, binding.downloadApp)
            binding.downloadLoadingBytes.stopShimmer()
            binding.downloadLoadingBytes.isGone = true
            binding.downloadBytesBar.isVisible = stats.used > 0
        }

        observe(downloadViewModel.availableBytes) {
            updateStorageInfo(
                binding.root.context,
                it,
                R.string.free_storage,
                binding.downloadFreeTxt,
                binding.downloadFree
            )
        }
        observe(downloadViewModel.usedBytes) {
            updateStorageInfo(
                binding.root.context,
                it,
                R.string.used_storage,
                binding.downloadUsedTxt,
                binding.downloadUsed
            )

            val hasBytes = it > 0
            binding.downloadLoadingBytes.stopShimmer()
            binding.downloadLoadingBytes.isGone = true
            binding.downloadBytesBar.isVisible = hasBytes
        }
        observe(downloadViewModel.downloadBytes) {
            updateStorageInfo(
                binding.root.context,
                it,
                R.string.app_storage,
                binding.downloadAppTxt,
                binding.downloadApp
            )
        }
        observe(downloadQueueViewModel.childCards) { cards ->
            val size = cards.currentDownloads.size + cards.queue.size
            val context = binding.root.context
            val baseText = context.getString(R.string.download_queue)
            binding.downloadQueueText.text = if (size > 0) {
                "$baseText (${cards.currentDownloads.size}/$size)"
            } else {
                baseText
            }
        }

        observe(downloadViewModel.selectedBytes) {
            updateDeleteButton(downloadViewModel.selectedItemIds.value?.count() ?: 0, it)
        }

        binding.apply {
            btnDelete.setOnClickListener { view ->
                downloadViewModel.handleMultiDelete(view.context ?: return@setOnClickListener)
            }

            btnCancel.setOnClickListener {
                downloadViewModel.cancelSelection()
            }

            btnToggleAll.setOnClickListener {
                val allSelected = downloadViewModel.isAllHeadersSelected()
                if (allSelected) {
                    downloadViewModel.clearSelectedItems()
                } else {
                    downloadViewModel.selectAllHeaders()
                }
            }
        }

        observeNullable(downloadViewModel.selectedItemIds) { selection ->
            val isMultiDeleteState = selection != null
            val adapter = binding.downloadList.adapter as? DownloadAdapter
            adapter?.setIsMultiDeleteState(isMultiDeleteState)
            binding.downloadDeleteAppbar.isVisible = isMultiDeleteState
            binding.downloadAppbar.isGone = isMultiDeleteState

            if (selection == null) {
                activity?.detachBackPressedCallback("Downloads")
                return@observeNullable
            }
            activity?.attachBackPressedCallback("Downloads") {
                downloadViewModel.cancelSelection()
            }
            updateDeleteButton(selection.count(), downloadViewModel.selectedBytes.value ?: 0L)

            binding.btnDelete.isVisible = selection.isNotEmpty()
            binding.selectItemsText.isVisible = selection.isEmpty()

            val allSelected = downloadViewModel.isAllHeadersSelected()
            if (allSelected) {
                binding.btnToggleAll.setText(R.string.deselect_all)
            } else binding.btnToggleAll.setText(R.string.select_all)
        }

        val adapter = DownloadAdapter(
            { click -> handleItemClick(click) },
            { click ->
                if (click.action == DOWNLOAD_ACTION_DELETE_FILE) {
                    context?.let { ctx ->
                        downloadViewModel.handleSingleDelete(ctx, click.data.id)
                    }
                } else handleDownloadClick(click)
            },
            { itemId, isChecked ->
                if (isChecked) {
                    downloadViewModel.addSelected(itemId)
                } else downloadViewModel.removeSelected(itemId)
            }
        )

        fun applyDownloadColumns() {
            val cols = PlusSettings.downloadsColumns
            binding.downloadColumnsButton.text = cols.toString()
            adapter.setGridColumns(cols)
            if (cols <= 1) {
                binding.downloadList.setLinearListLayout(
                    isHorizontal = false,
                    nextRight = FOCUS_SELF,
                    nextDown = R.id.download_queue_button,
                )
            } else {
                binding.downloadList.layoutManager = GridLayoutManager(requireContext(), cols)
            }
        }

        binding.downloadList.apply {
            setHasFixedSize(true)
            setItemViewCacheSize(20)
            itemAnimator = null
            setRecycledViewPool(com.lagradost.cloudstream3.ui.search.SearchAdapter.sharedPool)
            this.adapter = adapter
        }
        applyDownloadColumns()

        binding.apply {
            downloadColumnsButton.setOnClickListener {
                val act = activity ?: return@setOnClickListener
                val labels = (1..4).map { n ->
                    resources.getQuantityString(R.plurals.source_columns, n, n)
                }
                com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                    act,
                    getString(R.string.source_columns_description, PlusSettings.downloadsColumns),
                    labels,
                    (PlusSettings.downloadsColumns - 1).coerceIn(0, 3),
                    downloadColumnsButton
                ) { idx ->
                    PlusSettings.downloadsColumns = idx + 1
                    applyDownloadColumns()
                }
            }

            downloadSortButton.setOnClickListener {
                val act = activity ?: return@setOnClickListener
                val activeAutoCount = PlusSettings.autoDownloadedLog.keys.count {
                    com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.isKnown(act, it)
                }
                val labels = mutableListOf(
                    getString(R.string.downloads_sort_newest),
                    getString(R.string.downloads_sort_oldest),
                    getString(R.string.downloads_sort_name),
                    getString(R.string.downloads_sort_size),
                )
                val autoClearIdx = if (activeAutoCount > 0) {
                    labels.add(getString(R.string.clear_auto_downloads_format, activeAutoCount))
                    labels.lastIndex
                } else -1
                val activeStatuses = com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadStatus
                val hasActive = activeStatuses.values.any {
                    it == com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType.IsDownloading
                }
                val hasPaused = activeStatuses.values.any {
                    it == com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType.IsPaused
                }
                val pauseAllIdx = if (hasActive) {
                    labels.add(getString(R.string.downloads_pause_all))
                    labels.lastIndex
                } else -1
                val resumeAllIdx = if (hasPaused) {
                    labels.add(getString(R.string.downloads_resume_all))
                    labels.lastIndex
                } else -1
                labels.add(getString(R.string.cleanup_duplicates_broken))
                val cleanupIdx = labels.lastIndex
                com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                    act,
                    getString(R.string.downloads_sort),
                    labels,
                    PlusSettings.downloadsSort.coerceIn(0, 3),
                    downloadSortButton
                ) { idx ->
                    if (idx == autoClearIdx) {
                        androidx.appcompat.app.AlertDialog.Builder(act, R.style.AlertDialogCustom)
                            .setTitle(R.string.clear_auto_downloads)
                            .setMessage(getString(R.string.clear_auto_downloads_confirm, activeAutoCount))
                            .setPositiveButton(R.string.delete) { _, _ ->
                                com.lagradost.cloudstream3.utils.downloader.AutoDownload.clearAllAutoDownloads(
                                    act,
                                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
                                ) { deleted ->
                                    main {
                                        downloadViewModel.updateHeaderList(act)
                                        showToast(getString(R.string.clear_auto_downloads_done, deleted))
                                    }
                                }
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                        return@showOptions
                    }
                    if (idx == pauseAllIdx) {
                        com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadStatus.forEach { (id, status) ->
                            if (status == com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType.IsDownloading) {
                                com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadEvent.invoke(
                                    Pair(id, com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadActionType.Pause)
                                )
                            }
                        }
                        return@showOptions
                    }
                    if (idx == resumeAllIdx) {
                        com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadStatus.forEach { (id, status) ->
                            if (status == com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType.IsPaused) {
                                com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadEvent.invoke(
                                    Pair(id, com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadActionType.Resume)
                                )
                            }
                        }
                        return@showOptions
                    }
                    if (idx == cleanupIdx) {
                        ioSafe {
                            val scan = StorageCleanup.scan(act.applicationContext)
                            main {
                                if (scan.totalCount == 0) {
                                    showToast(R.string.cleanup_nothing_found, Toast.LENGTH_SHORT)
                                } else {
                                    androidx.appcompat.app.AlertDialog.Builder(act, R.style.AlertDialogCustom)
                                        .setTitle(R.string.cleanup_duplicates_broken)
                                        .setMessage(
                                            getString(
                                                R.string.cleanup_confirm_message,
                                                scan.brokenCount,
                                                scan.duplicateCount
                                            )
                                        )
                                        .setPositiveButton(R.string.delete) { _, _ ->
                                            ioSafe {
                                                val removed = StorageCleanup.clean(act.applicationContext, scan)
                                                main {
                                                    downloadViewModel.updateHeaderList(act)
                                                    showToast(getString(R.string.cleanup_done_format, removed))
                                                }
                                            }
                                        }
                                        .setNegativeButton(R.string.cancel, null)
                                        .show()
                                }
                            }
                        }
                        return@showOptions
                    }
                    PlusSettings.downloadsSort = idx
                    applyFiltersAndSort(binding)
                }
            }

            openLocalVideoButton.isGone = true
            downloadStreamButton.apply {
                isGone = isLayout(TV)
                text = ""
                shrink()
                setOnClickListener { showStreamInputDialog(it.context) }
            }

            downloadQueueButton.setOnClickListener {
                activity?.navigate(R.id.action_navigation_global_to_navigation_download_queue)
            }

            downloadSearchInput.doOnTextChanged { text, _, _, _ ->
                searchQuery = text?.toString().orEmpty()
                downloadSearchClear.isVisible = searchQuery.isNotEmpty()
                applyFiltersAndSort(binding)
            }
            downloadSearchInput.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    hideKeyboard()
                    true
                } else false
            }
            downloadSearchClear.setOnClickListener {
                downloadSearchInput.setText("")
                hideKeyboard()
            }
            downloadFilterMode.setOnClickListener {
                val act = activity ?: return@setOnClickListener
                val labels = listOf(
                    getString(R.string.downloads_filter_all),
                    getString(R.string.downloads_filter_manual),
                    getString(R.string.downloads_filter_auto),
                )
                com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                    act,
                    getString(R.string.downloads_filter_type),
                    labels,
                    filterMode.coerceIn(0, 2),
                    downloadFilterMode
                ) { idx ->
                    filterMode = idx
                    applyFiltersAndSort(binding)
                }
            }
            downloadFilterSource.setOnClickListener {
                val act = activity ?: return@setOnClickListener
                val sources = latestHeaders.map { it.data.apiName }.filter { it.isNotBlank() }.distinct().sorted()
                val labels = listOf(getString(R.string.downloads_filter_all_sources)) + sources
                val selectedIdx = if (filterSource == null) 0 else (sources.indexOf(filterSource) + 1).coerceAtLeast(0)
                com.lagradost.cloudstream3.ui.search.CompactSortDialog.showOptions(
                    act,
                    getString(R.string.downloads_filter_source),
                    labels,
                    selectedIdx,
                    downloadFilterSource
                ) { idx ->
                    filterSource = if (idx == 0) null else sources.getOrNull(idx - 1)
                    applyFiltersAndSort(binding)
                }
            }

            downloadStreamButtonTv.isFocusableInTouchMode = isLayout(TV)
            downloadAppbar.isFocusableInTouchMode = isLayout(TV)

            downloadStreamButtonTv.setOnClickListener { showStreamInputDialog(it.context) }
            steamImageviewHolder.isVisible = isLayout(TV)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            binding.downloadList.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                handleScroll(scrollY - oldScrollY)
            }
        }

        context?.let { downloadViewModel.updateHeaderList(it) }
    }

    private fun handleItemClick(click: DownloadHeaderClickEvent) {
        when (click.action) {
            DOWNLOAD_ACTION_GO_TO_CHILD -> {
                if (click.data.type.isEpisodeBased()) {
                    val folder =
                        getFolderName(DOWNLOAD_EPISODE_CACHE, click.data.id.toString())
                    activity?.navigate(
                        R.id.action_navigation_downloads_to_navigation_download_child,
                        DownloadChildFragment.newInstance(click.data.name, folder)
                    )
                }
            }

            DOWNLOAD_ACTION_LOAD_RESULT -> {
                val card = com.lagradost.cloudstream3.ui.search.SearchHelper.card(click.data.url, click.data.apiName, click.data.name, click.data.poster)
                if (!com.lagradost.cloudstream3.ui.search.SearchHelper.playOnTap(card, com.lagradost.cloudstream3.utils.PlusSettings.PlayOnTapPlace.LIBRARY, activity))
                    activity?.loadResult(click.data.url, click.data.apiName, click.data.name)
            }
        }
    }

    private fun updateDeleteButton(count: Int, selectedBytes: Long) {
        val formattedSize = formatShortFileSize(context, selectedBytes)
        binding?.btnDelete?.text =
            getString(R.string.delete_format).format(count, formattedSize)
    }

    private fun updateStorageInfo(
        context: Context,
        bytes: Long,
        @StringRes stringRes: Int,
        textView: TextView?,
        view: View?
    ) {
        textView?.text = getString(R.string.storage_size_format).format(
            getString(stringRes),
            formatShortFileSize(context, bytes)
        )
        view?.setLayoutWidth(bytes)
    }

    private fun openLocalVideo() {
        val intent = Intent()
            .setAction(Intent.ACTION_GET_CONTENT)
            .setType("video/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
            .addFlags(FLAG_GRANT_READ_URI_PERMISSION) // Request temporary access
        safe {
            videoResultLauncher.launchSafe(
                Intent.createChooser(
                    intent,
                    getString(R.string.open_local_video)
                )
            )
        }
    }

    private fun showStreamInputDialog(context: Context) {
        val dialog = Dialog(context, R.style.AlertDialogCustom)
        val binding = StreamInputBinding.inflate(dialog.layoutInflater)
        dialog.setContentView(binding.root)
        dialog.show()

        var preventAutoSwitching = false
        binding.hlsSwitch.setOnClickListener { preventAutoSwitching = true }

        binding.streamReferer.doOnTextChanged { text, _, _, _ ->
            if (!preventAutoSwitching) activateSwitchOnHls(text?.toString(), binding)
        }

        (activity?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip?.getItemAt(
            0
        )?.text?.toString()?.let { copy ->
            val fixedText = copy.trim()
            binding.streamUrl.setText(fixedText)
            activateSwitchOnHls(fixedText, binding)
        }

        binding.applyBtt.setOnClickListener {
            val url = binding.streamUrl.text?.toString()?.trim()
            if (url.isNullOrEmpty()) {
                showToast(R.string.error_invalid_url, Toast.LENGTH_SHORT)
            } else {
                val referer = binding.streamReferer.text?.toString()?.trim()?.ifBlank { null }
                val forceHls = binding.hlsSwitch.isChecked
                val appCtx = context.applicationContext
                dialog.dismissSafe(activity)
                showToast(R.string.network_stream_resolving, Toast.LENGTH_SHORT)
                ioSafe {
                    val resolved = UniversalStreamExtractor.resolve(url, referer, forceHls)
                    if (resolved != null && resolved.links.isNotEmpty()) {
                        main {
                            activity?.navigate(
                                R.id.global_to_navigation_player,
                                GeneratorPlayer.newInstance(
                                    LinkGenerator(
                                        resolved.links.map { BasicLink(it.url, it.name) },
                                        extract = false,
                                        refererUrl = referer ?: url,
                                        id = resolved.pageUrl.hashCode()
                                    ), 0
                                )
                            )
                        }
                        val saved = UniversalStreamExtractor.downloadToTransfer(appCtx, resolved)
                        if (saved) {
                            main {
                                downloadViewModel.updateHeaderList(appCtx)
                                showToast(R.string.network_stream_added, Toast.LENGTH_SHORT)
                            }
                        }
                    } else {
                        // Do not show a false "No links found" toast — let GeneratorPlayer try LinkGenerator(extract = true)
                        main {
                            activity?.navigate(
                                R.id.global_to_navigation_player,
                                GeneratorPlayer.newInstance(
                                    LinkGenerator(
                                        listOf(BasicLink(url)),
                                        extract = true,
                                        refererUrl = referer,
                                        id = url.hashCode()
                                    ), 0
                                )
                            )
                        }
                    }
                }
            }
        }

        binding.cancelBtt.setOnClickListener {
            dialog.dismissSafe(activity)
        }
    }

    private fun activateSwitchOnHls(text: String?, binding: StreamInputBinding) {
        binding.hlsSwitch.isChecked = safe {
            URI(text).path?.substringAfterLast(".")?.contains("m3u")
        } == true
    }

    private fun handleScroll(dy: Int) {
        binding?.downloadStreamButton?.shrink()
    }

    // Open local video from files using content provider x safeFile
    private val videoResultLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val selectedVideoUri = result.data?.data ?: return@registerForActivityResult
        playUri(activity ?: return@registerForActivityResult, selectedVideoUri)
    }
}