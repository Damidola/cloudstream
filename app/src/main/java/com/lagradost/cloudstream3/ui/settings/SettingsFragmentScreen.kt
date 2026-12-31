package com.lagradost.cloudstream3.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityOptionsCompat
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.HiddenVideosDialog
import com.lagradost.cloudstream3.ui.NavTabs
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.profileImages
import com.lagradost.cloudstream3.utils.GitInfo.currentCommitHash
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.TV
import com.lagradost.cloudstream4.compose.circleBorder
import com.lagradost.cloudstream4.compose.focusOutline
import com.lagradost.cloudstream4.compose.isLayout
import com.lagradost.cloudstream4.theme.CloudStreamPreviewTheme
import com.mihon.material.padding
import com.mihon.presentation.settings.SearchableSettings
import com.mihon.presentation.settings.SettingSearchResults
import com.mihon.presentation.settings.SettingsData
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object SettingsFragmentScreen : Screen {
    fun <I> ActivityResultLauncher<I>.launchSafe(input : I, options: ActivityOptionsCompat? = null) {
        try {
            this.launch(input = input, options = options)
        } catch (_ : ActivityNotFoundException) {
            showToast(R.string.app_not_found_error)
        } catch (t : Throwable) {
            /** This should not ever happen, but again Java is wack */
            showToast(t.toString())
            logError(t)
        }
    }

    val screens = persistentListOf(
        SettingsNavigation(
            title = R.string.settings_plus,
            navigation = R.id.action_navigation_global_to_navigation_settings_plus,
            screen = SettingsPlusScreen,
            icon = R.drawable.ic_baseline_tune_24,
            subtitle = persistentListOf(R.string.watch_types, R.string.search_parallel)
        ),
        SettingsNavigation(
            title = R.string.category_general,
            navigation = R.id.action_navigation_global_to_navigation_settings_general,
            screen = SettingsGeneralScreen,
            icon = R.drawable.build_24px,
            subtitle = persistentListOf(
                R.string.extension_language,
                R.string.title_downloads,
                R.string.pref_category_accounts,
                R.string.pref_category_security,
                R.string.pref_category_bypass,
                R.string.pref_category_links
            )
        ),
        SettingsNavigation(
            title = R.string.category_player,
            navigation = R.id.action_navigation_global_to_navigation_settings_player,
            screen = SettingsPlayerScreen,
            icon = R.drawable.play_arrow_24px,
            subtitle = persistentListOf(
                R.string.pref_category_subtitles,
                R.string.pref_category_player_features,
                R.string.pref_category_gestures,
                R.string.pref_category_player_layout,
                R.string.pref_category_cache
            )
        ),
        /*SettingsNavigation(
            title = R.string.category_providers,
            navigation = R.id.action_navigation_global_to_navigation_settings_providers,
            screen = SettingsProvidersScreen,
            icon = R.drawable.build_24px,
        ),*/
        SettingsNavigation(
            title = R.string.category_ui,
            navigation = R.id.action_navigation_global_to_navigation_settings_ui,
            screen = SettingsUIScreen,
            icon = R.drawable.format_paint_24px,
            subtitle = persistentListOf(
                R.string.pref_category_looks,
                R.string.pref_category_ui_features,
                R.string.search_poster_img_des,
                R.string.poster_ui_settings
            )
        ),
        SettingsNavigation(
            title = R.string.category_updates,
            navigation = R.id.action_navigation_global_to_navigation_settings_updates,
            screen = SettingsUpdatesScreen,
            icon = R.drawable.mobile_arrow_down_24px,
            subtitle = persistentListOf(
                R.string.pref_category_app_updates,
                R.string.pref_category_backup,
                R.string.pref_category_extensions,
                R.string.pref_category_actions
            )
        ),
        SettingsNavigation(
            title = R.string.pref_category_extensions,
            navigation = R.id.action_navigation_global_to_navigation_settings_extensions,
            screen = null,
            icon = R.drawable.extension_24px,
            subtitle = persistentListOf(R.string.add_repository)
        ),
    )

    @Immutable
    data class SettingsNavigation(
        val title: Int,
        val navigation: Int,
        val screen: SearchableSettings?,
        val icon: Int,
        val subtitle: PersistentList<Int>,
    )


    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    override fun Content() {
        val textFieldState = rememberTextFieldState()

        val outerListState = rememberScrollState()

        val parentFirstScrollConnection = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    val delta = available.y
                    return if (delta < 0 && outerListState.canScrollForward) {
                        val consumed = outerListState.dispatchRawDelta(-delta)
                        Offset(0f, -consumed)
                    } else {
                        Offset.Zero
                    }
                }
            }
        }

        Scaffold { _ ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
            // Only scroll when the content really does not fit, and never stretch at the edges
            val scrollable by remember {
                derivedStateOf {
                    val max = outerListState.maxValue
                    max > 0 && max != Int.MAX_VALUE
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(
                        state = outerListState,
                        overscrollEffect = null,
                        enabled = scrollable
                    )
            ) {
                // The header and the list are measured in the same pass, so the first frame
                // already has the final row heights
                SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { childConstraints ->
                val child = childConstraints.copy(minWidth = 0, minHeight = 0)
                val header = subcompose("header") {
                Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(MaterialTheme.padding.small))

                val default = DataStoreHelper.getDefaultAccount(
                    LocalContext.current
                )
                val flow by DataStoreHelper.selectedAccountNumberFlow.collectAsState()
                val account = remember(flow) {
                    DataStoreHelper.getCurrentAccount() ?: default
                }

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .focusOutline()
                        .clickable {
                            activity.navigate(
                                R.id.accountSelectActivity,
                                Bundle().apply { putBoolean("isFromMainActivity", true) }
                            )
                        }
                        .padding(
                            vertical = MaterialTheme.padding.large,
                            horizontal = MaterialTheme.padding.medium
                        )
                ) {
                    val defaultRes =
                        profileImages.getOrNull(account.defaultImageIndex) ?: profileImages.first()
                    val customImage = account.customImage

                    if (customImage.isNullOrBlank()) {
                        androidx.compose.foundation.Image(
                            painter = painterResource(id = defaultRes),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.circleBorder(50.dp),
                            contentDescription = null,
                        )
                    } else {
                        AsyncImage(
                            contentScale = ContentScale.Crop,
                            model = customImage,
                            placeholder = painterResource(id = defaultRes),
                            error = painterResource(id = defaultRes),
                            modifier = Modifier.circleBorder(50.dp),
                            contentDescription = null,
                        )
                    }
                    Spacer(modifier = Modifier.width(MaterialTheme.padding.medium))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = account.name,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = "${stringResource(R.string.title_settings)} · ${simpleVersionLabel()}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    AndroidView(
                        factory = { UpdateButton(it) },
                        modifier = Modifier.padding(end = 10.dp).size(56.dp)
                    )
                }

                Spacer(modifier = Modifier.height(MaterialTheme.padding.small))
                SettingsSearch(textFieldState = textFieldState)
                Spacer(modifier = Modifier.height(MaterialTheme.padding.small))

                }
                }.map { it.measure(child) }
                val listTop = header.sumOf { it.height }
                val body = subcompose("body") {
                SettingSearchResults(
                    nestedScrollConnection = parentFirstScrollConnection,
                    searchKey = textFieldState.text.toString(),
                    deferredItems = ::generateSearchItems,
                    onItemClick = { item ->
                        SearchableSettings.highlightKey = item.highlightKey
                        activity?.navigate(item.navigation)
                    }, empty = {
                        Column(
                            modifier = Modifier.nestedScroll(parentFirstScrollConnection)
                        ) {
                            val density = LocalDensity.current
                            val available = if (viewportHeight > 0) {
                                with(density) { (viewportHeight - listTop).toDp() }
                            } else {
                                LocalConfiguration.current.screenHeightDp.dp - 340.dp
                            }
                            SettingsGrid(availableHeight = available)
                        }
                    })
                }.map { it.measure(child) }
                val width = maxOf(
                    childConstraints.minWidth,
                    (header + body).maxOfOrNull { it.width } ?: 0
                )
                val height = maxOf(
                    childConstraints.minHeight,
                    listTop + body.sumOf { it.height }
                )
                layout(width, height) {
                    var y = 0
                    for (placeable in header + body) {
                        placeable.placeRelative(0, y)
                        y += placeable.height
                    }
                }
                }

            }
            }
        }
    }

    @Composable
    @NonRestartableComposable
    fun generateSearchItems() =
        screens.mapNotNull { item ->
            val contents = item.screen?.getPreferences() ?: return@mapNotNull null
            SettingsData(
                title = stringResource(item.title),
                navigation = item.navigation,
                contents = contents
            )
        }.toPersistentList()

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
    @Composable
    fun SettingsSearch(textFieldState: TextFieldState) {
        var hasFocus by remember { mutableStateOf(false) }
        var isWritable by remember { mutableStateOf(false) }
        val focusProgress by animateFloatAsState(targetValue = if (hasFocus) 1.0f else 0.0f)
        val focusManager = LocalFocusManager.current
        val focusRequester = remember { FocusRequester() }
        val isTv = isLayout(TV)
        TextField(
            state = textFieldState,
            keyboardOptions = KeyboardOptions.Default.copy(
                imeAction = ImeAction.Search,
                /**
                 * We do not want to pull up the keyboard when navigating to the item on TV, therefore
                 * we listen to when the TV user presses some key to "extra" focus it
                 *
                 * showKeyboardOnFocus is somewhat bugged, so need to change this to true when you
                 * press it, as otherwise no keyboard will show even with keyboardController
                 * */
                showKeyboardOnFocus = if (isTv) isWritable else true
            ),
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp - 12.dp * focusProgress)
                .focusOutline(enabled = isTv, CircleShape)
                .onFocusChanged { newFocus ->
                    hasFocus = newFocus.hasFocus
                    /** Loss of focus -> readonly */
                    if (!newFocus.hasFocus) {
                        isWritable = false
                    }
                }
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { keyEvent ->
                    if (isWritable || !isTv || !hasFocus || keyEvent.type != KeyEventType.KeyUp) {
                        return@onPreviewKeyEvent false
                    }

                    /** Focus + press once -> writable */
                    return@onPreviewKeyEvent when (keyEvent.key) {
                        Key.Enter, Key.DirectionCenter, Key.NumPadEnter, Key.Spacebar -> {
                            isWritable = true
                            true
                        }

                        else -> false
                    }
                },
            placeholder = {
                Text(text = stringResource(R.string.search_hint))
            },
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedLeadingIconColor = MaterialTheme.colorScheme.onBackground,
                unfocusedTrailingIconColor = MaterialTheme.colorScheme.onBackground,
                focusedTrailingIconColor = MaterialTheme.colorScheme.onBackground,
                focusedLeadingIconColor = MaterialTheme.colorScheme.onBackground,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                cursorColor = MaterialTheme.colorScheme.onBackground,
            ),
            leadingIcon = {
                Crossfade(
                    targetState = hasFocus,
                    label = "leftsearch",
                ) { value ->
                    if (value) {
                        IconButton(onClick = {
                            textFieldState.edit { replace(0, length, "") }
                            focusManager.clearFocus()
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.keyboard_arrow_left_24px),
                                contentDescription = null
                            )
                        }
                    } else {
                        IconButton(onClick = {
                            focusRequester.requestFocus()
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.search_icon),
                                contentDescription = null
                            )
                        }
                    }
                }
            },
            trailingIcon = {
                Crossfade(
                    targetState = hasFocus,
                    label = "rightsearch",
                ) { value ->
                    if (value) {
                        IconButton(onClick = {
                            textFieldState.edit { replace(0, length, "") }
                        }) {
                            Icon(
                                painter = painterResource(R.drawable.close_24px),
                                contentDescription = null
                            )
                        }
                    }
                }
            },
        )

        val keyboardController = LocalSoftwareKeyboardController.current
        DisposableEffect(Unit) {
            onDispose {
                keyboardController?.hide()
            }
        }
    }

    private class Card(val title: String, val icon: Int, val onClick: () -> Unit)

    /** A single grouped list that adapts its row height to the available screen space */
    @Composable
    fun SettingsGrid(availableHeight: Dp = 464.dp) {
        // Everything that is not in the bar at the bottom
        // History has its own row below Blacklist, also when it is not a tab at the bottom
        val missing = NavTabs.missing().filter { it != NavTabs.HISTORY }.map { tab ->
            Card(stringResource(tab.title), tab.plainIcon) { activity?.navigate(tab.id) }
        }
        val hidden = Card(
            stringResource(R.string.hidden_videos), R.drawable.ic_baseline_visibility_off_24
        ) {
            activity?.let { HiddenVideosDialog(it).show() }
        }
        val history = Card(
            stringResource(R.string.history_title), R.drawable.history_toggle_off_24px
        ) {
            activity?.navigate(R.id.navigation_history)
        }
        val statistics = Card(
            stringResource(R.string.statistics_title), R.drawable.ic_baseline_equalizer_24
        ) {
            activity?.navigate(R.id.navigation_statistics)
        }
        val section = screens.flatMap { tab ->
            val card = Card(stringResource(tab.title), tab.icon) {
                // Clear it if we have already set it but navigated back instantly
                SearchableSettings.highlightKey = null
                activity?.navigate(tab.navigation)
            }
            if (tab.title == R.string.category_updates) listOf(card, statistics) else listOf(card)
        }
        val cards = missing + hidden + history + section
        val foreground = MaterialTheme.colorScheme.onBackground
        val shape = RoundedCornerShape(18.dp)
        val groups = listOf(cards.take(missing.size + 2), cards.drop(missing.size + 2))
            .filter { it.isNotEmpty() }
        val dividerCount = cards.size - groups.size
        // Round down so that rounding of the rows does not create a few pixels of scrolling
        val rowHeight = with(LocalDensity.current) {
            val fixed = 12.dp.roundToPx() +
                10.dp.roundToPx() * (groups.size - 1).coerceAtLeast(0) +
                1.dp.roundToPx() * dividerCount
            ((availableHeight.roundToPx() - fixed).coerceAtLeast(0) /
                cards.size.coerceAtLeast(1)).toDp()
        }.coerceIn(48.dp, 56.dp)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            groups.forEach { group ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(foreground.copy(alpha = 0.06f))
                        .border(1.dp, foreground.copy(alpha = 0.06f), shape)
                ) {
                    group.forEachIndexed { index, card ->
                        if (index > 0) {
                            Box(
                                modifier = Modifier
                                    .padding(start = 60.dp, end = 16.dp)
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(foreground.copy(alpha = 0.08f))
                            )
                        }
                        SettingsCard(
                            card,
                            Modifier.fillMaxWidth().heightIn(min = rowHeight)
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsCard(card: Card, modifier: Modifier) {
        val foreground = MaterialTheme.colorScheme.onBackground
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = modifier
                .focusOutline(shape = RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = card.onClick)
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.width(30.dp)
            ) {
                Icon(
                    painter = painterResource(card.icon),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = foreground.copy(alpha = 0.9f)
                )
            }
            Text(
                text = card.title,
                style = MaterialTheme.typography.titleMedium,
                color = foreground,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = foreground.copy(alpha = 0.45f)
            )
        }
    }

    /** plus-239 is shown as v1 */
    private const val PLUS_VERSION_BASE = 238

    private fun simpleVersionLabel(): String =
        if (BuildConfig.PLUS_BUILD > 0) {
            "v${(BuildConfig.PLUS_BUILD - PLUS_VERSION_BASE).coerceAtLeast(1)}"
        } else {
            BuildConfig.VERSION_NAME
        }

    @Composable
    fun BuildStamp() {
        val (commitHash, buildTimestamp) = remember {
            val commitHash = activity?.currentCommitHash() ?: ""
            val buildTimestamp = SimpleDateFormat.getDateTimeInstance(
                DateFormat.LONG, DateFormat.MEDIUM,
                Locale.getDefault()
            ).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date(BuildConfig.BUILD_DATE)).replace("UTC", "")
            commitHash to buildTimestamp
        }

        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .focusOutline()
                .clickable {
                    clipboardHelper(
                        txt(R.string.extension_version),
                        "${BuildConfig.VERSION_NAME} $commitHash $buildTimestamp"
                    )
                },
        ) {
            ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                Text(text = BuildConfig.VERSION_NAME)
                if (commitHash != "") {
                    Text("•")
                    Text(text = commitHash)
                }
                Text("•")
                Text(text = buildTimestamp)
            }
        }
    }
}


@PreviewLightDark
@Composable
fun Preview() {
    CloudStreamPreviewTheme {
        SettingsFragmentScreen.Content()
    }
}