package com.sparkweather.app

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import com.sparkweather.core.model.ForecastTab
import com.sparkweather.core.model.SavedLocation
import com.sparkweather.core.model.WeatherCondition
import com.sparkweather.core.model.WeatherSnapshot
import kotlinx.coroutines.flow.first
import kotlin.math.abs

/** The parts of a [CityPage] from top to bottom. A page with n parts has all those below n. */
internal object CityPagePart {
    const val HEADER = 0
    /** The hours that show before the strip is scrolled. */
    const val HOURS = 1

    /** The days that show before the page is scrolled; the card has its full height from the start. */
    const val DAYS = 2

    // What a still page does not show from here on
    const val MORE_HOURS = 3
    const val MORE_DAYS = 4
    const val MAP = 5
    const val WAVES = 6

    /** Air quality, then the rows of square cards, each a part of its own. */
    const val METRICS = 7
    const val METRIC_ROWS = 6
    const val FOOTER = METRICS + METRIC_ROWS
    const val COUNT = FOOTER + 1

    /** What a page needs at the least to fill the screen while it is not scrolled. */
    const val FILL_SCREEN = DAYS + 1
}

/** What a page shows of the things that change by themselves or from another page. */
internal data class PageContent(
    val location: SavedLocation,
    val snapshot: WeatherSnapshot,
    val demoOverride: WeatherCondition?,
    val forecastTab: ForecastTab,
    val note: String?
) {
    /** False until the city's first forecast: there are no figures to show then, only its sky. */
    val hasWeather: Boolean get() = demoOverride != null || snapshot.isLive
}

/** How far one city's page is built, and what it shows. */
@Stable
internal class PageAssembly(startsInView: Boolean, first: PageContent, private val isInView: () -> Boolean) {
    private var built by mutableIntStateOf(if (startsInView) CityPagePart.FILL_SCREEN else 0)
    private var shown by mutableStateOf(first)
    private var latest by mutableStateOf(first)

    val isComplete: Boolean get() = built >= CityPagePart.COUNT
    val fillsScreen: Boolean get() = built >= CityPagePart.FILL_SCREEN
    val isOutdated: Boolean get() = shown != latest
    val hasWork: Boolean get() = !isComplete || isOutdated

    /** One frame's worth of work. */
    fun advance() {
        if (isOutdated) shown = latest else built = (built + 1).coerceAtMost(CityPagePart.COUNT)
    }

    /** How many parts to show. A page that comes into view early gets at once what fills the screen. */
    fun parts(isScrolled: () -> Boolean): Int = when {
        isComplete || !isInView() -> built
        isScrolled() -> CityPagePart.COUNT
        else -> maxOf(built, CityPagePart.FILL_SCREEN)
    }

    /** [now] for a page in view; one out of sight keeps what it had until its turn comes. */
    fun content(now: PageContent): PageContent = if (isInView()) now else shown

    fun update(now: PageContent) {
        latest = now
        if (isInView()) shown = now
    }
}

/**
 * Builds and updates the cities' pages. All of a page takes several frames' time, which was a hitch
 * in every swipe. So the pages beside the one in view are put together one part per frame while the
 * pager rests, the nearest first, and stand ready before anybody swipes to them.
 */
@Stable
internal class PageAssemblies(private val pager: PagerState) {
    private val pages = mutableStateMapOf<Int, PageAssembly>()

    fun add(page: Int, assembly: PageAssembly) {
        pages[page] = assembly
    }

    fun remove(page: Int, assembly: PageAssembly) {
        if (pages[page] === assembly) pages.remove(page)
    }

    private fun next(): PageAssembly? = nextPage(pages, pager.currentPage, pager.isScrollInProgress)

    /** Returns once there is nothing left to build and the pages stand still. */
    suspend fun awaitDone() {
        snapshotFlow { !pager.isScrollInProgress && next() == null }.first { it }
    }

    suspend fun run() {
        while (true) {
            snapshotFlow { next() != null }.first { it }
            withFrameNanos { }
            next()?.advance()
        }
    }

    companion object {
        /** Pages kept on each side: enough for a few flings in a row, before there is time to build more. */
        const val READY_BESIDE = 3

        /**
         * Whose turn it is. During a swipe only a neighbour that could not yet fill the screen: building
         * it now costs less than all at once when it comes into view. A page further away gets only
         * what a fling past it shows; its lower cards wait until it is next door. Building those as
         * well took half of the time after a start, most of it for pages nobody goes to.
         */
        fun nextPage(pages: Map<Int, PageAssembly>, current: Int, isScrolling: Boolean): PageAssembly? = pages.entries
            .filter { (page, assembly) ->
                val isBeside = abs(page - current) <= 1
                when {
                    isScrolling -> isBeside && !assembly.fillsScreen
                    isBeside -> assembly.hasWork
                    else -> !assembly.fillsScreen || assembly.isOutdated
                }
            }
            .minByOrNull { (page, _) -> abs(page - current) }
            ?.value
    }
}

@Composable
internal fun rememberPageAssemblies(pager: PagerState): PageAssemblies {
    val assemblies = remember(pager) { PageAssemblies(pager) }
    LaunchedEffect(assemblies) { assemblies.run() }
    return assemblies
}

/** The assembly of [page], which is to show [content]. */
@Composable
internal fun PageAssemblies.rememberPage(page: Int, pager: PagerState, content: PageContent): PageAssembly {
    // Its cards come with the first forecast, one after another like those of a new page
    val assembly = remember(page, pager, content.hasWeather) {
        val isInView by derivedStateOf { pager.layoutInfo.visiblePagesInfo.any { it.index == page } }
        PageAssembly(
            startsInView = Snapshot.withoutReadObservation { pager.currentPage == page },
            first = content
        ) { isInView }
    }
    DisposableEffect(this, assembly) {
        add(page, assembly)
        onDispose { remove(page, assembly) }
    }
    SideEffect { assembly.update(content) }
    return assembly
}

/** Waits for the end of a swipe, so that new data does not redraw a page while it moves. */
internal suspend fun PagerState.awaitRest() {
    snapshotFlow { isScrollInProgress }.first { !it }
}
