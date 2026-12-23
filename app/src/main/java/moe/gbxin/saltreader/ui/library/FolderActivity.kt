package moe.gbxin.saltreader.ui.library

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import moe.gbxin.saltreader.R
import moe.gbxin.saltreader.SaltReaderApplication
import moe.gbxin.saltreader.data.ComicBook
import moe.gbxin.saltreader.data.LibraryFilter
import moe.gbxin.saltreader.data.LibraryLayout
import moe.gbxin.saltreader.data.LibrarySort
import moe.gbxin.saltreader.data.ShelfItem
import moe.gbxin.saltreader.data.SmartFolderGrouper
import moe.gbxin.saltreader.ui.LocalizedActivity
import moe.gbxin.saltreader.ui.components.TooltipIconButton
import moe.gbxin.saltreader.ui.icons.GridView
import moe.gbxin.saltreader.ui.reader.ReaderActivity
import moe.gbxin.saltreader.ui.settings.SettingsActivity
import moe.gbxin.saltreader.ui.theme.SaltReaderTheme

/**
 * 智能文件夹详情页（独立 Activity，沿用系统原生进出页面转场动画）。
 */
class FolderActivity : LocalizedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val folderKey = intent.getStringExtra(EXTRA_FOLDER_KEY)
        val initialTitle = intent.getStringExtra(EXTRA_FOLDER_TITLE).orEmpty()
        if (folderKey.isNullOrBlank()) {
            finish()
            return
        }
        val app = application as SaltReaderApplication
        setContent {
            val settings by app.settings.state.collectAsStateWithLifecycle()
            SaltReaderTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
                amoledBlack = settings.amoledBlack,
            ) {
                FolderScreen(
                    folderKey = folderKey,
                    initialTitle = initialTitle,
                    onOpenBook = { book ->
                        startActivity(
                            Intent(this, ReaderActivity::class.java)
                                .putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id),
                        )
                    },
                    onOpenSettings = {
                        startActivity(Intent(this, SettingsActivity::class.java))
                    },
                    onBack = { finish() },
                )
            }
        }
    }

    companion object {
        const val EXTRA_FOLDER_KEY = "folder_key"
        const val EXTRA_FOLDER_TITLE = "folder_title"

        fun createIntent(context: Context, folderKey: String, folderTitle: String): Intent =
            Intent(context, FolderActivity::class.java)
                .putExtra(EXTRA_FOLDER_KEY, folderKey)
                .putExtra(EXTRA_FOLDER_TITLE, folderTitle)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun FolderScreen(
    folderKey: String,
    initialTitle: String,
    onOpenBook: (ComicBook) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
) {
    val vm: LibraryViewModel = viewModel()
    val context = LocalContext.current
    val app = context.applicationContext as SaltReaderApplication
    val repo = app.library
    val allBooks by repo.books.collectAsStateWithLifecycle()
    val ready by repo.ready.collectAsStateWithLifecycle()

    val settingsState = app.settings.state
    val libraryLayout by rememberSettingField(settingsState) { it.libraryLayout }
    val libraryColumns by rememberSettingField(settingsState) { it.libraryColumns }
    val titleSizeSp by rememberSettingField(settingsState) { it.libraryTitleSizeSp }
    val metaVisible by rememberSettingField(settingsState) { it.libraryMetaVisible }
    val metaTextSizeSp by rememberSettingField(settingsState) { it.libraryMetaTextSizeSp }
    val metaFields by rememberSettingField(settingsState) { it.libraryMetaFields }

    var filter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.TITLE) }
    var sortAscending by rememberSaveable { mutableStateOf(true) }
    var showLayoutSheet by rememberSaveable { mutableStateOf(false) }
    var selectedBookId by rememberSaveable { mutableStateOf<String?>(null) }

    val folderState by produceState<Pair<Boolean, ShelfItem.Folder?>>(
        initialValue = false to null,
        allBooks,
        folderKey,
        ready,
    ) {
        if (!ready) {
            value = false to null
            return@produceState
        }
        value = true to withContext(Dispatchers.Default) {
            SmartFolderGrouper.group(allBooks, LibrarySort.TITLE, ascending = true)
                .firstOrNull { it is ShelfItem.Folder && it.key == folderKey } as? ShelfItem.Folder
        }
    }
    val folderLoaded = folderState.first
    val folder = folderState.second
    val folderTitle = folder?.title ?: initialTitle
    val visibleBooks by produceState<List<ComicBook>>(
        initialValue = emptyList(),
        folder,
        filter,
        sort,
        sortAscending,
    ) {
        val members = folder?.books.orEmpty()
        if (members.isEmpty()) {
            value = emptyList()
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val filtered = members.filter { book ->
                when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.READING -> !book.finished && (book.currentPage > 0 || book.lastReadAt != null)
                    LibraryFilter.UNREAD -> book.currentPage == 0 && book.lastReadAt == null
                }
            }
            val comparator: Comparator<ComicBook> = when (sort) {
                LibrarySort.RECENT -> compareBy { it.lastReadAt ?: it.addedAt }
                LibrarySort.ADDED -> compareBy { it.addedAt }
                LibrarySort.TITLE -> compareBy { it.title }
                LibrarySort.PROGRESS -> compareBy { it.progress }
            }
            filtered.sortedWith(if (sortAscending) comparator else comparator.reversed())
        }
    }

    LaunchedEffect(ready, folderLoaded, folder) {
        if (ready && folderLoaded && folder == null) onBack()
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            if (event is LibraryEvent.Message) snackbar.showSnackbar(event.text)
        }
    }

    val selectedBook = remember(selectedBookId, allBooks) {
        selectedBookId?.let { id -> allBooks.firstOrNull { it.id == id } }
    }

    val listMode = libraryLayout == LibraryLayout.LIST
    val effectiveColumns = remember(libraryLayout, libraryColumns) {
        when {
            libraryLayout == LibraryLayout.LIST -> 1
            libraryColumns > 0 -> libraryColumns
            else -> 2
        }
    }
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val density = LocalDensity.current
    val coverTargetWidthPx = remember(windowWidthPx, density, effectiveColumns, listMode) {
        if (listMode) {
            LIST_COVER_TARGET_WIDTH_PX
        } else with(density) {
            val contentPx = (windowWidthPx - 16.dp.roundToPx() * 2).coerceAtLeast(1)
            val gapPx = 12.dp.roundToPx() * (effectiveColumns - 1).coerceAtLeast(0)
            val columnPx = ((contentPx - gapPx) / effectiveColumns).coerceAtLeast(1)
            (columnPx * 1.15f).roundToInt().coerceIn(240, 1280)
        }
    }

    val gridState = rememberLazyGridState()
    val showCollapsedTitle by remember {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 }
    }
    val collapsedTitleAlpha by animateFloatAsState(
        targetValue = if (showCollapsedTitle) 1f else 0f,
        animationSpec = tween(180),
        label = "folder-collapsed-title-alpha",
    )
    val topBarContainerColor by animateColorAsState(
        targetValue = if (showCollapsedTitle) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.background
        },
        animationSpec = tween(180),
        label = "folder-topbar-color",
    )
    val layoutDirection = LocalLayoutDirection.current
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            // 上滑收起时才在单行顶栏显示跑马灯标题；展开态大标题放在列表首行完整换行渲染。
            TopAppBar(
                title = {
                    Text(
                        text = folderTitle,
                        maxLines = 1,
                        modifier = Modifier
                            .graphicsLayer { alpha = collapsedTitleAlpha }
                            .basicMarquee(),
                    )
                },
                navigationIcon = {
                    TooltipIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        label = stringResource(R.string.library_folder_back),
                        onClick = onBack,
                        anchorBelow = true,
                    )
                },
                actions = {
                    TooltipIconButton(
                        icon = Icons.Filled.GridView,
                        label = stringResource(R.string.library_action_layout),
                        onClick = { showLayoutSheet = true },
                        anchorBelow = true,
                    )
                    TooltipIconButton(
                        icon = Icons.Filled.Settings,
                        label = stringResource(R.string.library_action_settings),
                        onClick = onOpenSettings,
                        anchorBelow = true,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = topBarContainerColor,
                ),
            )
        },
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(effectiveColumns),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    PaddingValues(
                        start = innerPadding.calculateLeftPadding(layoutDirection),
                        top = innerPadding.calculateTopPadding(),
                        end = innerPadding.calculateRightPadding(layoutDirection),
                        bottom = 0.dp,
                    ),
                ),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 112.dp + navBarBottom),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "folder-title", contentType = "title", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = folderTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 4.dp),
                )
            }

            item(key = "folder-header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) {
                ShelfHeader(
                    selectedFilter = filter,
                    selectedSort = sort,
                    sortAscending = sortAscending,
                    onFilter = { filter = it },
                    onSort = { sort = it },
                    onSortAscending = { sortAscending = it },
                )
            }

            if (visibleBooks.isEmpty()) {
                item(key = "folder-no-results", contentType = "no-results", span = { GridItemSpan(maxLineSpan) }) {
                    NoResults(searching = false)
                }
            } else {
                items(
                    items = visibleBooks,
                    key = { it.id },
                    contentType = { "book" },
                ) { book ->
                    BookCard(
                        book = book,
                        coverFile = remember(book.id) { repo.coverFile(book) },
                        coverTargetWidthPx = coverTargetWidthPx,
                        titleSizeSp = titleSizeSp,
                        listMode = listMode,
                        coverOnly = libraryLayout == LibraryLayout.COVER_ONLY,
                        showMeta = metaVisible,
                        metaTextSizeSp = metaTextSizeSp,
                        metaFields = metaFields,
                        onClick = { onOpenBook(book) },
                        onLongClick = { selectedBookId = book.id },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }

    if (showLayoutSheet) {
        LayoutSheet(
            settingsState = settingsState,
            onSettingsChange = { transform -> app.settings.update(transform) },
            onDismiss = { showLayoutSheet = false },
        )
    }

    selectedBook?.let { book ->
        BookActionsSheet(
            book = book,
            coverFile = remember(book.id) { repo.coverFile(book) },
            onDismiss = { selectedBookId = null },
            onRead = {
                selectedBookId = null
                onOpenBook(book)
            },
            onToggleFinished = {
                vm.toggleFinished(book)
                selectedBookId = null
            },
            onRename = { title ->
                vm.rename(book, title)
                selectedBookId = null
            },
            onDelete = {
                vm.delete(book)
                selectedBookId = null
            },
        )
    }
}
