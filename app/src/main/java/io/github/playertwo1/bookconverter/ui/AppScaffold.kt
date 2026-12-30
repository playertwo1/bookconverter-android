package io.github.playertwo1.bookconverter.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.playertwo1.bookconverter.ui.activity.ActivityScreen
import io.github.playertwo1.bookconverter.ui.library.LibraryScreen
import io.github.playertwo1.bookconverter.ui.library.PdfConversionScreen
import io.github.playertwo1.bookconverter.ui.library.ScannedPdfRoute
import io.github.playertwo1.bookconverter.ui.quicktranslate.QuickTranslateScreen
import io.github.playertwo1.bookconverter.ui.review.ReviewExportScreen
import io.github.playertwo1.bookconverter.ui.series.SeriesDetailRoute
import io.github.playertwo1.bookconverter.ui.series.SeriesScreen
import io.github.playertwo1.bookconverter.ui.settings.ProvidersScreen
import io.github.playertwo1.bookconverter.ui.settings.SettingsScreen
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.EditorialIcons
import io.github.playertwo1.bookconverter.ui.theme.rememberReducedMotionEnabled
import io.github.playertwo1.bookconverter.ui.translate.BatchTranslationScreen
import io.github.playertwo1.bookconverter.ui.translate.NewTranslationScreen
import io.github.playertwo1.bookconverter.ui.verify.VerificationScreen
import androidx.compose.material3.Surface as M3Surface

enum class Tab(val label: String) {
    Biblioteca("Biblioteca"),
    Series("Séries"),
    Atividade("Atividade"),
    Ajustes("Ajustes"),
}

@Composable
fun AppScaffold(
    initialTab: Tab = Tab.Biblioteca,
    requestedTab: Tab? = null,
    onRequestedTabConsumed: () -> Unit = {},
    initialRestoreMessage: String? = null,
    onRestoreCompleted: (String) -> Unit = {},
) {
    val screenStores: ScreenStoreRegistry = viewModel()
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var openBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var translateBookId by rememberSaveable { mutableStateOf<Long?>(null) }
    var translateBookIds by rememberSaveable(
        stateSaver = listSaver(
            save = { it },
            restore = { it },
        ),
    ) { mutableStateOf<List<Long>>(emptyList()) }
    var reviewJobId by rememberSaveable { mutableStateOf<Long?>(null) }
    var openSeriesId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showProviders by rememberSaveable { mutableStateOf(false) }
    var showQuickTranslate by rememberSaveable { mutableStateOf(false) }
    var showPdfConversion by rememberSaveable { mutableStateOf(false) }
    var showScannedPdf by rememberSaveable { mutableStateOf(false) }
    var pendingScannedPdfUri by rememberSaveable { mutableStateOf<String?>(null) }
    var restoreBannerMessage by rememberSaveable { mutableStateOf(initialRestoreMessage) }
    var libraryStatusMessage by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(requestedTab) {
        if (requestedTab != null) {
            openBookId = null
            translateBookId = null
            translateBookIds = emptyList()
            reviewJobId = null
            openSeriesId = null
            showProviders = false
            showQuickTranslate = false
            showPdfConversion = false
            showScannedPdf = false
            pendingScannedPdfUri = null
            tab = requestedTab
            onRequestedTabConsumed()
        }
    }
    val verifyTransition = updateTransition(targetState = openBookId, label = "library-detail-transition")
    val activeStoreKeys = remember(
        openBookId,
        verifyTransition.currentState,
        verifyTransition.targetState,
        translateBookId,
        translateBookIds,
        reviewJobId,
    ) {
        buildSet {
            openBookId?.let { add(ScreenStoreKeys.verify(it)) }
            verifyTransition.currentState?.let { add(ScreenStoreKeys.verify(it)) }
            verifyTransition.targetState?.let { add(ScreenStoreKeys.verify(it)) }
            translateBookId?.let { add(ScreenStoreKeys.translate(it)) }
            translateBookIds.takeIf { it.isNotEmpty() }?.let { add(ScreenStoreKeys.batchTranslate(it)) }
            reviewJobId?.let { add(ScreenStoreKeys.review(it)) }
        }
    }
    SideEffect {
        screenStores.syncActiveKeys(activeStoreKeys)
    }
    val saveableStateHolder = rememberSaveableStateHolder()
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    Box(Modifier.fillMaxSize().background(BookconverterTheme.colors.background)) {
        val translating = translateBookId
        val translatingBatch = translateBookIds
        val reviewing = reviewJobId
        val openingSeries = openSeriesId
        when {
            showPdfConversion -> {
                PdfConversionScreen(
                    onBack = { showPdfConversion = false },
                    onOpenBook = { id ->
                        showPdfConversion = false
                        openBookId = id
                    },
                    onOpenScannedPdf = { uri ->
                        showPdfConversion = false
                        pendingScannedPdfUri = uri?.toString()
                        showScannedPdf = true
                    },
                )
            }
            showProviders -> {
                BackHandler { showProviders = false }
                ProvidersScreen(onBack = { showProviders = false })
            }
            showQuickTranslate -> {
                QuickTranslateScreen(
                    onBack = { showQuickTranslate = false },
                    onOpenProviders = { showProviders = true },
                )
            }
            showScannedPdf -> {
                val closeScannedPdf = {
                    pendingScannedPdfUri = null
                    showScannedPdf = false
                }
                ScannedPdfRoute(
                    initialUri = pendingScannedPdfUri?.let(Uri::parse),
                    onInitialUriConsumed = { pendingScannedPdfUri = null },
                    onBack = closeScannedPdf,
                    onOpenProviders = { showProviders = true },
                )
            }
            reviewing != null -> {
                BackHandler { reviewJobId = null }
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides screenStores.ownerFor(ScreenStoreKeys.review(reviewing)),
                ) {
                    ReviewExportScreen(
                        jobId = reviewing,
                        onBack = { reviewJobId = null },
                        onOpenSettings = {
                            reviewJobId = null
                            openBookId = null
                            tab = Tab.Ajustes
                        },
                        onOpenProviders = { showProviders = true },
                    )
                }
            }
            translatingBatch.isNotEmpty() -> {
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides screenStores.ownerFor(ScreenStoreKeys.batchTranslate(translatingBatch)),
                ) {
                    BatchTranslationScreen(
                        bookIds = translatingBatch,
                        onBack = { translateBookIds = emptyList() },
                        onOpenProviders = { showProviders = true },
                        onStarted = {
                            translateBookIds = emptyList()
                            openBookId = null
                            tab = Tab.Atividade
                        },
                        onOpenActivity = {
                            translateBookIds = emptyList()
                            openBookId = null
                            tab = Tab.Atividade
                        },
                    )
                }
            }
            translating != null -> {
                BackHandler { translateBookId = null }
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides screenStores.ownerFor(ScreenStoreKeys.translate(translating)),
                ) {
                    NewTranslationScreen(
                        translating,
                        onBack = { translateBookId = null },
                        onOpenProviders = { showProviders = true },
                        onStarted = {
                            translateBookId = null
                            openBookId = null
                            tab = Tab.Atividade
                        },
                    )
                }
            }
            openingSeries != null -> {
                SeriesDetailRoute(
                    seriesId = openingSeries,
                    onBack = { openSeriesId = null },
                )
            }
            else -> {
                verifyTransition.AnimatedContent(
                    transitionSpec = {
                        val navMs = motion.durationOrZero(motion.navigationMs, reducedMotion)
                        val fadeMs = motion.durationOrZero(motion.stateChangeMs, reducedMotion)
                        if (targetState != null) {
                            (slideInHorizontally(tween(navMs)) { it / 12 } + fadeIn(tween(navMs)))
                                .togetherWith(fadeOut(tween(fadeMs)))
                        } else {
                            fadeIn(tween(fadeMs))
                                .togetherWith(slideOutHorizontally(tween(navMs)) { it / 12 } + fadeOut(tween(navMs)))
                        }
                    },
                ) { bookId ->
                    if (bookId != null) {
                        // Back from the translation returns here, since openBookId is kept.
                        BackHandler { openBookId = null }
                        CompositionLocalProvider(
                            LocalViewModelStoreOwner provides screenStores.ownerFor(ScreenStoreKeys.verify(bookId)),
                        ) {
                            VerificationScreen(
                                bookId,
                                onBack = { openBookId = null },
                                onStartTranslation = { translateBookId = it },
                                onReviewExport = { reviewJobId = it },
                                onOpenActivity = {
                                    openBookId = null
                                    tab = Tab.Atividade
                                },
                                onBookDeleted = { message ->
                                    openBookId = null
                                    tab = Tab.Biblioteca
                                    libraryStatusMessage = message
                                },
                            )
                        }
                    } else {
                        Box(Modifier.fillMaxSize()) {
                            Crossfade(
                                targetState = tab,
                                animationSpec = tween(
                                    durationMillis = motion.durationOrZero(motion.stateChangeMs, reducedMotion),
                                ),
                                label = "main-tab-crossfade",
                            ) { currentTab ->
                                saveableStateHolder.SaveableStateProvider("tab-${currentTab.name}") {
                                    when (currentTab) {
                                        Tab.Biblioteca -> LibraryScreen(
                                            onOpenBook = { openBookId = it },
                                            onBatchTranslate = { ids -> translateBookIds = ids },
                                            onReviewExport = { reviewJobId = it },
                                            onOpenActivity = {
                                                openBookId = null
                                                tab = Tab.Atividade
                                            },
                                            onOpenQuickTranslate = { showQuickTranslate = true },
                                            onConvertPdf = { showPdfConversion = true },
                                            onOpenScannedPdf = {
                                                pendingScannedPdfUri = null
                                                showScannedPdf = true
                                            },
                                            onOpenProviders = { showProviders = true },
                                            restoreBannerMessage = restoreBannerMessage,
                                            onDismissRestoreBanner = { restoreBannerMessage = null },
                                            externalMessage = libraryStatusMessage,
                                            onConsumeExternalMessage = { libraryStatusMessage = null },
                                        )
                                        Tab.Series -> SeriesScreen(
                                            onOpenSeries = { openSeriesId = it },
                                        )
                                        Tab.Atividade -> ActivityScreen(
                                            onReviewExport = { reviewJobId = it },
                                            onOpenProviders = { showProviders = true },
                                            onOpenLibrary = { tab = Tab.Biblioteca },
                                            onOpenSettings = { tab = Tab.Ajustes },
                                            onStartNewTranslation = { translateBookId = it },
                                        )
                                        Tab.Ajustes -> SettingsScreen(
                                            onOpenProviders = { showProviders = true },
                                            onOpenActivity = { tab = Tab.Atividade },
                                            onRestoreCompleted = { message ->
                                                openBookId = null
                                                translateBookId = null
                                                translateBookIds = emptyList()
                                                reviewJobId = null
                                                openSeriesId = null
                                                showProviders = false
                                                showQuickTranslate = false
                                                showPdfConversion = false
                                                showScannedPdf = false
                                                pendingScannedPdfUri = null
                                                tab = Tab.Biblioteca
                                                onRestoreCompleted(message)
                                            },
                                        )
                                    }
                                }
                            }
                            FloatingNav(
                                selected = tab,
                                onSelect = { tab = it },
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingNav(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val colors = BookconverterTheme.colors
    val spacing = BookconverterTheme.spacing
    val radii = BookconverterTheme.radii
    val motion = BookconverterTheme.motion
    val reducedMotion = rememberReducedMotionEnabled()
    val transitionDuration = motion.durationOrZero(motion.stateChangeMs, reducedMotion)

    // 24dp side margins come from the wrapper; the inner Row keeps the pills off the capsule edge.
    M3Surface(
        modifier = modifier
            .navigationBarsPadding()
            .consumeWindowInsets(WindowInsets.statusBars)
            .displayCutoutPadding()
            .padding(start = spacing.xl, end = spacing.xl, bottom = spacing.xs)
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp),
        shape = radii.pill,
        color = colors.surface,
        tonalElevation = BookconverterTheme.elevation.overlay,
        shadowElevation = BookconverterTheme.elevation.overlay,
        border = BorderStroke(1.dp, colors.stroke),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(6.dp)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab.entries.forEach { tab ->
                val isSelected = tab == selected
                val pillBackground by animateColorAsState(
                    targetValue = if (isSelected) colors.accentSoft else Color.Transparent,
                    animationSpec = tween(durationMillis = transitionDuration),
                    label = "navPillBackground",
                )
                val contentColor by animateColorAsState(
                    targetValue = if (isSelected) colors.textPrimary else colors.textSecondary,
                    animationSpec = tween(durationMillis = transitionDuration),
                    label = "navContentColor",
                )
                val iconTint by animateColorAsState(
                    targetValue = if (isSelected) colors.accentText else colors.textSecondary,
                    animationSpec = tween(durationMillis = transitionDuration),
                    label = "navIconTint",
                )
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .defaultMinSize(minHeight = spacing.touchTarget)
                        .clip(radii.pill)
                        .background(pillBackground)
                        .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(tab) })
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = tab.icon(),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = tab.label,
                        color = contentColor,
                        style = BookconverterTheme.typography.captionText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private fun Tab.icon(): ImageVector = when (this) {
    Tab.Biblioteca -> EditorialIcons.BookOpen
    Tab.Series -> EditorialIcons.SeriesLayers
    Tab.Atividade -> EditorialIcons.ActivityBolt
    Tab.Ajustes -> EditorialIcons.SettingsGear
}
