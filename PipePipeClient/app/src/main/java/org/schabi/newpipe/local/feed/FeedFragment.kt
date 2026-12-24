/*
 * Copyright 2019 Mauricio Colli <mauriciocolli@outlook.com>
 * FeedFragment.kt is part of NewPipe
 *
 * License: GPL-3.0+
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */

package org.schabi.newpipe.local.feed

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Parcelable
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import com.xwray.groupie.GroupieAdapter
import com.xwray.groupie.Item
import com.xwray.groupie.OnAsyncUpdateListener
import com.xwray.groupie.OnItemClickListener
import com.xwray.groupie.OnItemLongClickListener
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.CompositeDisposable
import kotlinx.coroutines.launch
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.databinding.FragmentFeedBinding
import org.schabi.newpipe.error.ErrorInfo
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.error.UserAction
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.fragments.BackPressable
import org.schabi.newpipe.fragments.BaseStateFragment
import org.schabi.newpipe.info_list.ItemViewMode
import org.schabi.newpipe.info_list.dialog.InfoItemDialog
import org.schabi.newpipe.ktx.animate
import org.schabi.newpipe.ktx.animateHideRecyclerViewAllowingScrolling
import org.schabi.newpipe.ktx.slideUp
import org.schabi.newpipe.local.feed.FeedUiState.Screen
import org.schabi.newpipe.local.feed.FeedUiState.Subtitle
import org.schabi.newpipe.local.feed.item.StreamItem
import org.schabi.newpipe.local.feed.service.FeedLoad
import org.schabi.newpipe.local.feed.service.FeedLoadService
import org.schabi.newpipe.player.PlayerService
import org.schabi.newpipe.player.playqueue.PlayQueue
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.DeviceUtils
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.ThemeHelper.getGridSpanCountStreams
import org.schabi.newpipe.util.ThemeHelper.getItemViewMode
import org.schabi.newpipe.util.ThemeHelper.shouldUseGridLayout
import org.schabi.newpipe.util.ToolbarFilterHelper
import org.schabi.newpipe.util.selection.SelectionController
import org.schabi.newpipe.util.selection.SelectionToolbar
import org.schabi.newpipe.util.selection.StreamSelectionActions

/**
 * Shows the new videos of the subscriptions. The fragment only draws the [FeedUiState] and passes
 * on what the user does, all decisions are made by [FeedViewModel].
 */
class FeedFragment : BaseStateFragment<FeedUiState>(), BackPressable {
    private var _feedBinding: FragmentFeedBinding? = null
    private val feedBinding get() = _feedBinding!!

    private val viewModel: FeedViewModel by viewModels {
        FeedViewModel.factory(requireContext(), groupId)
    }
    private val repository by lazy { DatabaseFeedRepository(requireContext(), groupId) }
    private val disposables = CompositeDisposable()

    private val groupId: Long
        get() = arguments?.getLong(KEY_GROUP_ID, FeedGroupEntity.GROUP_ALL_ID)
            ?: FeedGroupEntity.GROUP_ALL_ID
    private var groupName = ""

    private val settingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key -> onSettingChanged(key) }
    private var updateListViewModeOnResume = false
    private var updatePullToRefreshOnResume = false
    private var isPullToRefreshEnabled = true

    private val selection = SelectionController<Long>()
    private var selectionToolbar: SelectionToolbar? = null

    private val searchField by lazy {
        ToolbarFilterHelper(activity, viewModel::onQueryChanged) { viewModel.onQueryChanged(null) }
    }

    // Everything below belongs to the current view.
    private lateinit var groupAdapter: GroupieAdapter
    private lateinit var header: FeedHeader
    private lateinit var unavailableChannelsPrompt: UnavailableChannelsPrompt
    private var items: List<StreamItem> = emptyList()
    private var renderedState: FeedUiState? = null
    private var scrollToTopAfterUpdate = false
    private var scrollPositionAfterUpdate: Parcelable? = null
    private var shownFailureId: Int? = null
    private var shownChannelErrorsId: Int? = null
    private var retrySnackbar: Snackbar? = null
    private var notLoadedDialog: AlertDialog? = null
    private var infoItemDialog: InfoItemDialog? = null

    init {
        setHasOptionsMenu(true)
    }

    // /////////////////////////////////////////////////////////////////////////
    // Lifecycle
    // /////////////////////////////////////////////////////////////////////////

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        groupName = arguments?.getString(KEY_GROUP_NAME).orEmpty()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(settingsListener)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_feed, container, false)
    }

    override fun onViewCreated(rootView: View, savedInstanceState: Bundle?) {
        // super.onViewCreated() calls initListeners() which require the binding to be initialized
        _feedBinding = FragmentFeedBinding.bind(rootView)
        header = FeedHeader(feedBinding)
        unavailableChannelsPrompt = UnavailableChannelsPrompt(requireContext(), repository)
        feedBinding.playlistControl.root.configure(getString(R.string.list_control_page_feed))
        super.onViewCreated(rootView, savedInstanceState)

        if (groupId != FeedGroupEntity.GROUP_ALL_ID) {
            NewPipeDatabase.getInstance(requireContext()).feedGroupDAO().observeGroup(groupId)
                .observe(viewLifecycleOwner) { group ->
                    groupName = group?.name.orEmpty()
                    if (isResumed) updateGroupTitle()
                }
        }
        updatePullToRefreshState()

        groupAdapter = GroupieAdapter().apply {
            setOnItemClickListener(itemClickListener)
            setOnItemLongClickListener(itemLongClickListener)
            // the scroll position can only be restored once the streams are there
            stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        }
        feedBinding.itemsList.adapter = groupAdapter
        setupListViewMode()

        selection.setListener { controller ->
            selectionToolbar?.update(controller)
            applySelectionToItems()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::handleResult)
            }
        }
        // Tabs next to the visible one are started, too, but must not bother the user.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.uiState.collect(::showNotices)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val state = viewModel.uiState.value
        if (isErrorPanelVisible && state.screen != Screen.ERROR) {
            // super brings back the last error, no matter what happened in the meantime
            renderScreen(state)
        }

        header.renderOldestUpdate(state.oldestUpdate)
        groupAdapter.notifyItemRangeChanged(
            0, groupAdapter.itemCount, StreamItem.UPDATE_RELATIVE_TIME
        )

        // The action bar is shared by all fragments, so only the visible one may occupy it.
        selectionToolbar = SelectionToolbar.bind(
            activity, R.menu.menu_stream_selection, selection, ::onSelectionAction
        )
        state.query?.let { searchField.open(it, showKeyboard = false) }

        if (updateListViewModeOnResume) {
            updateListViewModeOnResume = false
            // the other layout replaces all rows, so the position is lost until that is done
            scrollPositionAfterUpdate = feedBinding.itemsList.layoutManager?.onSaveInstanceState()
            setupListViewMode()
            renderRows(state, scrollToTop = false)
        }
        if (updatePullToRefreshOnResume) {
            updatePullToRefreshOnResume = false
            updatePullToRefreshState()
        }
    }

    override fun onPause() {
        super.onPause()
        searchField.detach()
        selectionToolbar?.release()
        selectionToolbar = null
    }

    override fun onDestroyView() {
        selection.setListener(null)
        header.stop()
        feedBinding.newItemsLoadedButton.animate().setListener(null).cancel()
        unavailableChannelsPrompt.dismiss()
        notLoadedDialog?.dismiss()
        notLoadedDialog = null
        infoItemDialog?.dismiss()
        infoItemDialog = null
        retrySnackbar?.dismiss()
        retrySnackbar = null
        feedBinding.itemsList.adapter = null
        _feedBinding = null

        items = emptyList()
        renderedState = null
        scrollToTopAfterUpdate = false
        scrollPositionAfterUpdate = null
        shownFailureId = null
        shownChannelErrorsId = null

        super.onDestroyView()
    }

    override fun onDestroy() {
        disposables.dispose()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(settingsListener)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBundle(KEY_SELECTION, Bundle().also { selection.saveState(it) })
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        selection.restoreState(savedInstanceState.getBundle(KEY_SELECTION))
    }

    // /////////////////////////////////////////////////////////////////////////
    // Setup
    // /////////////////////////////////////////////////////////////////////////

    private fun onSettingChanged(key: String?) {
        when (key) {
            getString(R.string.list_view_mode_key),
            getString(R.string.grid_layout_enabled_key),
            getString(R.string.grid_columns_key),
            getString(R.string.grid_columns_landscape_key) -> updateListViewModeOnResume = true
            getString(R.string.pull_to_refresh_key) -> updatePullToRefreshOnResume = true
        }
    }

    private fun setupListViewMode() {
        // does everything needed to setup the layouts for grid or list modes
        groupAdapter.spanCount = if (shouldUseGridLayout(context)) getGridSpanCountStreams(context) else 1
        feedBinding.itemsList.layoutManager = GridLayoutManager(requireContext(), groupAdapter.spanCount).apply {
            spanSizeLookup = groupAdapter.spanSizeLookup
        }
    }

    private fun updatePullToRefreshState() {
        isPullToRefreshEnabled = PreferenceManager.getDefaultSharedPreferences(requireContext())
            .getBoolean(getString(R.string.pull_to_refresh_key), true)
        feedBinding.swipeRefreshLayout.isEnabled = isPullToRefreshEnabled
    }

    override fun initListeners() {
        super.initListeners()
        feedBinding.swipeRefreshLayout.setOnRefreshListener { reloadContent() }
        feedBinding.refreshRootView.setOnClickListener { reloadContent() }
        feedBinding.refreshIcon.setOnClickListener { reloadContent() }
        // The subtitle takes long clicks, so clicks don't get through to the header behind it.
        feedBinding.refreshSubtitleText.setOnClickListener {
            if (viewModel.uiState.value.subtitle == Subtitle.NoMatches) {
                closeSearch()
            } else {
                reloadContent()
            }
        }
        feedBinding.refreshSubtitleText.setOnLongClickListener { onSubtitleLongClick() }
        feedBinding.newItemsLoadedButton.setOnClickListener {
            hideNewItemsLoaded()
            feedBinding.itemsList.scrollToPosition(0)
        }
        feedBinding.itemsList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                val isAtTop = !recyclerView.canScrollVertically(-1)
                if (newState == RecyclerView.SCROLL_STATE_IDLE && isAtTop) {
                    hideNewItemsLoaded()
                }
            }
        })
        feedBinding.itemsList.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (e.action == MotionEvent.ACTION_DOWN) {
                    searchField.clearFocus()
                }
                return false
            }
        })
        setupPlaylistControlListeners()
    }

    private fun setupPlaylistControlListeners() {
        val controls = feedBinding.playlistControl
        controls.playlistCtrlPlayAllButton.setOnClickListener {
            withPlayQueue { NavigationHelper.playOnMainPlayer(activity, it) }
        }
        controls.playlistCtrlPlayPopupButton.setOnClickListener {
            withPlayQueue { NavigationHelper.playOnPopupPlayer(activity, it, false) }
        }
        controls.playlistCtrlPlayBgButton.setOnClickListener {
            val shuffle = PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getBoolean(getString(R.string.random_music_play_mode_key), false)
            withPlayQueue {
                if (shuffle) {
                    NavigationHelper.playOnBackgroundPlayerShuffled(activity, it, false)
                } else {
                    NavigationHelper.playOnBackgroundPlayer(activity, it, false)
                }
            }
        }
        controls.playlistCtrlPlayPopupButton.setOnLongClickListener {
            withPlayQueue { NavigationHelper.enqueueOnPlayer(activity, it, PlayerService.PlayerType.POPUP) }
            true
        }
        controls.playlistCtrlPlayBgButton.setOnLongClickListener {
            withPlayQueue { NavigationHelper.enqueueOnPlayer(activity, it, PlayerService.PlayerType.AUDIO) }
            true
        }
    }

    /** Calls [action] with the shown streams, if there are any. */
    private fun withPlayQueue(action: (PlayQueue) -> Unit) {
        val streams = viewModel.uiState.value.rows.map { it.stream.stream.toStreamInfoItem() }
        if (streams.isNotEmpty()) {
            action(SinglePlayQueue(streams, 0))
        }
    }

    // /////////////////////////////////////////////////////////////////////////
    // Menu
    // /////////////////////////////////////////////////////////////////////////

    private fun updateGroupTitle() {
        activity.supportActionBar?.title = groupName.ifEmpty { getString(R.string.fragment_feed_title) }
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)
        val state = viewModel.uiState.value
        val isSearching = state.query != null
        activity.supportActionBar?.setDisplayShowTitleEnabled(!isSearching)
        updateGroupTitle()

        inflater.inflate(R.menu.menu_feed_fragment, menu)
        inflater.inflate(R.menu.menu_multi_select, menu)
        menu.findItem(R.id.action_search_feed).isVisible = !isSearching
        updateTogglePlayedItemsButton(menu.findItem(R.id.menu_item_feed_toggle_played_items))
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_multi_select -> selection.enter()
            R.id.menu_item_feed_toggle_played_items -> {
                viewModel.toggleShowPlayedItems()
                updateTogglePlayedItemsButton(item)
            }
            R.id.menu_item_feed_channel_list ->
                NavigationHelper.openFeedChannelsFragment(fm, groupId, groupName)
            R.id.action_search_feed -> {
                viewModel.onQueryChanged("")
                searchField.open()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun updateTogglePlayedItemsButton(menuItem: MenuItem) {
        val showPlayedItems = viewModel.uiState.value.showPlayedItems
        menuItem.isChecked = showPlayedItems
        menuItem.setIcon(
            if (showPlayedItems) R.drawable.ic_visibility_on else R.drawable.ic_visibility_off
        )
    }

    private fun closeSearch() {
        searchField.detach()
        viewModel.onQueryChanged(null)
    }

    override fun onBackPressed(): Boolean {
        if (viewModel.uiState.value.query == null) {
            return false
        }
        closeSearch()
        return true
    }

    // /////////////////////////////////////////////////////////////////////////
    // Multi-selection
    // /////////////////////////////////////////////////////////////////////////

    /** Marks the items according to the selection and refreshes their highlight only. */
    private fun applySelectionToItems() {
        for (item in items) {
            item.isItemSelected = selection.isSelected(item.id)
        }
        groupAdapter.notifyItemRangeChanged(0, groupAdapter.itemCount, StreamItem.UPDATE_SELECTION)
    }

    private fun onSelectionAction(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_selection_select_all -> selection.selectAll(items.map { it.id })
            R.id.action_selection_invert -> selection.invert(items.map { it.id })
            else -> {
                // in the order they are shown, including ones hidden by the search filter
                val streams = viewModel.uiState.value.streams.orEmpty()
                    .map { it.stream }
                    .filter { selection.isSelected(it.uid) }
                val handled = StreamSelectionActions.handle(this, disposables, item, streams)
                if (handled) {
                    selection.exit()
                }
                return handled
            }
        }
        return true
    }

    private val itemClickListener = OnItemClickListener { item, _ ->
        if (item !is StreamItem) {
            return@OnItemClickListener
        }
        if (selection.isActive) {
            selection.toggle(item.id)
        } else {
            val stream = item.streamWithState.stream
            NavigationHelper.openVideoDetailFragment(
                requireContext(), fm,
                stream.serviceId, stream.url, stream.title, null, false
            )
        }
    }

    private val itemLongClickListener = OnItemLongClickListener { item: Item<*>, _ ->
        if (item is StreamItem) {
            showInfoItemDialog(item.streamWithState.stream.toStreamInfoItem())
        }
        item is StreamItem
    }

    private fun showInfoItemDialog(item: StreamInfoItem) {
        infoItemDialog?.dismiss()
        infoItemDialog = InfoItemDialog.Builder(requireActivity(), requireContext(), this, item)
            .create()
            .also { it.show() }
    }

    // /////////////////////////////////////////////////////////////////////////
    // Rendering
    // /////////////////////////////////////////////////////////////////////////

    /** Draws [result], which may be the same as before. */
    override fun handleResult(result: FeedUiState) {
        val previous = renderedState
        renderedState = result

        if (previous?.screen != result.screen || previous.failure != result.failure) {
            renderScreen(result)
        }
        if (previous?.streams !== result.streams) {
            result.streams?.let { streams -> selection.retainOnly(streams.map { it.stream.uid }) }
        }
        if (previous?.rows !== result.rows) {
            val queryChanged =
                previous != null && previous.query.orEmpty() != result.query.orEmpty()
            renderRows(result, scrollToTop = queryChanged)
        }
        header.render(result)
        renderLoadingProgress(result.stage)
        // Setting the swipe spinner while disabled still shows it on some versions.
        feedBinding.swipeRefreshLayout.isRefreshing = result.isRefreshing && isPullToRefreshEnabled
    }

    private fun renderScreen(state: FeedUiState) {
        val screen = state.screen
        Log.d(TAG, "showing $screen")
        if (screen == Screen.ERROR && state.failure != null) {
            showError(ErrorInfo(state.failure.error, UserAction.REQUESTED_FEED, "Loading feed"))
        } else {
            hideErrorPanel()
        }

        if (screen == Screen.LIST) {
            feedBinding.itemsList.animate(true, 0)
        } else {
            feedBinding.itemsList.animateHideRecyclerViewAllowingScrolling()
        }
        val showHeader = screen == Screen.LIST || screen == Screen.EMPTY
        feedBinding.refreshRootView.animate(showHeader, if (showHeader) 200 else 0)
        feedBinding.emptyStateView.root.animate(screen == Screen.EMPTY, 200)

        val isLoading = screen == Screen.LOADING
        feedBinding.loadingProgressBar.animate(isLoading, if (isLoading) 400 else 0)
        feedBinding.loadingProgressText.animate(isLoading, if (isLoading) 200 else 0)
    }

    private fun renderRows(state: FeedUiState, scrollToTop: Boolean) {
        val itemVersion = when (getItemViewMode(requireContext())) {
            ItemViewMode.GRID -> StreamItem.ItemVersion.GRID
            ItemViewMode.CARD -> StreamItem.ItemVersion.CARD
            else -> StreamItem.ItemVersion.NORMAL
        }
        items = state.rows.map { row ->
            StreamItem(row.stream, itemVersion, row.isNew).apply {
                isItemSelected = selection.isSelected(id)
            }
        }
        scrollToTopAfterUpdate = scrollToTopAfterUpdate || scrollToTop
        // An update is dropped without calling the listener if there is a newer one.
        groupAdapter.updateAsync(items, false, rowsUpdateListener)
        feedBinding.playlistControl.root.isVisible = items.isNotEmpty()
    }

    /** Has to be a field, as the adapter only keeps a weak reference to it. */
    private val rowsUpdateListener = OnAsyncUpdateListener {
        val itemsList = _feedBinding?.itemsList
        if (scrollToTopAfterUpdate) {
            itemsList?.scrollToPosition(0)
        } else {
            scrollPositionAfterUpdate?.let { itemsList?.layoutManager?.onRestoreInstanceState(it) }
        }
        scrollToTopAfterUpdate = false
        scrollPositionAfterUpdate = null
    }

    /** The progress in the middle of the otherwise empty screen. */
    private fun renderLoadingProgress(stage: FeedLoad.Stage?) {
        val fetching = stage as? FeedLoad.Stage.FetchingChannels
        feedBinding.loadingProgressText.text = when {
            fetching != null -> "${fetching.done}/${fetching.total}"
            stage != null -> getString(R.string.feed_processing_message)
            else -> "∞/∞"
        }
        feedBinding.loadingProgressBar.isIndeterminate = fetching == null || fetching.done == 0
        if (fetching != null) {
            feedBinding.loadingProgressBar.max = fetching.total
            feedBinding.loadingProgressBar.progress = fetching.done
        }
    }

    // /////////////////////////////////////////////////////////////////////////
    // Notices, which are shown once
    // /////////////////////////////////////////////////////////////////////////

    private fun showNotices(state: FeedUiState) {
        val failure = state.failure
        if (failure == null) {
            retrySnackbar?.dismiss()
            retrySnackbar = null
        } else if (failure.id != shownFailureId) {
            shownFailureId = failure.id
            Log.e(TAG, "feed refresh failed", failure.error)
            // without content there is the error panel
            if (state.screen == Screen.LIST) {
                showRetrySnackbar()
            }
        }

        val channelErrors = state.channelErrors
        if (channelErrors != null && channelErrors.id != shownChannelErrorsId) {
            shownChannelErrorsId = channelErrors.id
            showChannelErrors(channelErrors)
        }

        if (state.announceNewStreams) {
            viewModel.onNewStreamsAnnounced()
            if (!selection.isActive) {
                showNewItemsLoaded()
            }
        }
    }

    private fun showRetrySnackbar() {
        retrySnackbar = Snackbar
            .make(feedBinding.itemsList, R.string.feed_load_error, Snackbar.LENGTH_LONG)
            .setAction(R.string.retry) { reloadContent() }
            .also { it.show() }
    }

    /**
     * Unavailable channels are offered for unsubscription one dialog at a time; every other error
     * goes into a single report.
     */
    private fun showChannelErrors(channelErrors: FeedUiState.ChannelErrors) {
        val (unavailable, others) = channelErrors.errors.partition {
            it is FeedLoadService.RequestException && it.cause is ContentNotAvailableException
        }
        if (others.isNotEmpty()) {
            ErrorUtil.showSnackbar(this, ErrorInfo(others, UserAction.REQUESTED_FEED, ""))
        }
        unavailableChannelsPrompt.show(
            unavailable.filterIsInstance<FeedLoadService.RequestException>()
        ) { viewModel.onChannelErrorsHandled(channelErrors.id) }
    }

    private fun showNewItemsLoaded() {
        feedBinding.newItemsLoadedButton.slideUp(
            250L,
            delay = 100,
            execOnEnd = {
                // Disabled animations would result in immediately hiding the button
                // after it showed up
                if (context?.let(DeviceUtils::hasAnimationsAnimatorDurationEnabled) == true) {
                    hideNewItemsLoaded(delay = 10_000)
                }
            }
        )
    }

    private fun hideNewItemsLoaded(delay: Long = 0) {
        _feedBinding?.newItemsLoadedButton?.animate(false, 200, delay = delay)
    }

    // /////////////////////////////////////////////////////////////////////////
    // Channels that were not loaded
    // /////////////////////////////////////////////////////////////////////////

    private fun onSubtitleLongClick(): Boolean {
        val notLoadedCount = when (val subtitle = viewModel.uiState.value.subtitle) {
            is Subtitle.NotLoaded -> subtitle.channelCount
            is Subtitle.Refreshing -> subtitle.notLoadedCount
            else -> 0
        }
        if (notLoadedCount == 0L) {
            return false
        }
        disposables.add(
            repository.notLoadedSubscriptions()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    { if (view != null && it.isNotEmpty()) showNotLoadedDialog(it) },
                    { Log.e(TAG, "Unable to load failed subscriptions", it) }
                )
        )
        return true
    }

    private fun showNotLoadedDialog(subscriptions: List<SubscriptionEntity>) {
        val names = subscriptions.map { it.name ?: it.url.orEmpty() }
        notLoadedDialog?.dismiss()
        notLoadedDialog = AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.feed_subscription_not_loaded_count, subscriptions.size))
            .setItems(names.toTypedArray()) { _, index ->
                val subscription = subscriptions[index]
                subscription.url?.let { url ->
                    NavigationHelper.openChannelFragment(
                        fm, subscription.serviceId, url, names[index]
                    )
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // /////////////////////////////////////////////////////////////////////////
    // Loading
    // /////////////////////////////////////////////////////////////////////////

    /** The stored streams are shown right away, only the user starts a refresh. */
    override fun doInitialLoadLogic() {}

    override fun reloadContent() {
        viewModel.onRefreshRequested()
        hideNewItemsLoaded()
        requireActivity().startService(
            Intent(requireContext(), FeedLoadService::class.java)
                .putExtra(FeedLoadService.EXTRA_GROUP_ID, groupId)
        )
    }

    companion object {
        const val KEY_GROUP_ID = "ARG_GROUP_ID"
        const val KEY_GROUP_NAME = "ARG_GROUP_NAME"
        private const val KEY_SELECTION = "selection"

        @JvmStatic
        fun newInstance(groupId: Long = FeedGroupEntity.GROUP_ALL_ID, groupName: String? = null): FeedFragment {
            val feedFragment = FeedFragment()
            feedFragment.arguments = bundleOf(KEY_GROUP_ID to groupId, KEY_GROUP_NAME to groupName)
            return feedFragment
        }
    }
}
