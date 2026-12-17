package com.mixify.music.ui.screens

import com.mixify.music.data.model.HomeShelf
import com.mixify.music.data.model.ShelfItem
import com.mixify.music.data.model.ShelfLayout
import com.mixify.music.sharedui.resources.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class HomeScreenTest {

    private fun shelf(title: String, layout: ShelfLayout = ShelfLayout.CARDS): HomeShelf =
        HomeShelf(
            title = title,
            items = listOf(
                ShelfItem(
                    title = "$title item",
                    subtitle = "Artist",
                    thumbnailUrl = null,
                    videoId = "vid_${title.hashCode()}",
                    browseId = null,
                    isVideo = layout == ShelfLayout.VIDEO,
                ),
            ),
            layout = layout,
        )

    @Test
    fun `greeting morning bounds`() {
        val early = LocalDateTime.of(2026, 1, 1, 5, 0)
        assertEquals(Res.string.greeting_morning, getGreetingForTime(early).first)
        assertEquals(Res.string.greeting_msg_05_07, getGreetingForTime(early).second)

        val lateMorning = LocalDateTime.of(2026, 1, 1, 11, 59)
        assertEquals(Res.string.greeting_morning, getGreetingForTime(lateMorning).first)
        assertEquals(Res.string.greeting_msg_10_11, getGreetingForTime(lateMorning).second)
    }

    @Test
    fun `greeting afternoon bounds`() {
        val noon = LocalDateTime.of(2026, 1, 1, 12, 0)
        assertEquals(Res.string.greeting_afternoon, getGreetingForTime(noon).first)
        assertEquals(Res.string.greeting_msg_12_13, getGreetingForTime(noon).second)

        val lateAfternoon = LocalDateTime.of(2026, 1, 1, 16, 59)
        assertEquals(Res.string.greeting_afternoon, getGreetingForTime(lateAfternoon).first)
        assertEquals(Res.string.greeting_msg_16, getGreetingForTime(lateAfternoon).second)
    }

    @Test
    fun `greeting evening bounds`() {
        val evening = LocalDateTime.of(2026, 1, 1, 17, 0)
        assertEquals(Res.string.greeting_evening, getGreetingForTime(evening).first)
        assertEquals(Res.string.greeting_msg_17_18, getGreetingForTime(evening).second)

        val lateEvening = LocalDateTime.of(2026, 1, 1, 20, 59)
        assertEquals(Res.string.greeting_evening, getGreetingForTime(lateEvening).first)
        assertEquals(Res.string.greeting_msg_19_20, getGreetingForTime(lateEvening).second)
    }

    @Test
    fun `greeting night bounds including midnight`() {
        val night = LocalDateTime.of(2026, 1, 1, 21, 0)
        assertEquals(Res.string.greeting_night, getGreetingForTime(night).first)
        assertEquals(Res.string.greeting_msg_21_22, getGreetingForTime(night).second)

        val midnight = LocalDateTime.of(2026, 1, 1, 0, 0)
        assertEquals(Res.string.greeting_night, getGreetingForTime(midnight).first)
        assertEquals(Res.string.greeting_msg_23_00, getGreetingForTime(midnight).second)

        val lateNight = LocalDateTime.of(2026, 1, 1, 4, 59)
        assertEquals(Res.string.greeting_night, getGreetingForTime(lateNight).first)
        assertEquals(Res.string.greeting_msg_03_04, getGreetingForTime(lateNight).second)
    }

    @Test
    fun `homeSectionId maps known shelves and falls back to video layout`() {
        assertEquals(HomeSectionIds.RECENTS, shelf("Recents", ShelfLayout.LIST).homeSectionId())
        assertEquals(HomeSectionIds.LISTEN_AGAIN, shelf("Listen again", ShelfLayout.LIST).homeSectionId())
        assertEquals(HomeSectionIds.LISTEN_AGAIN, shelf("Speed dial", ShelfLayout.CARDS).homeSectionId())
        assertEquals(HomeSectionIds.ALBUMS_SINGLES, shelf("Albums & singles").homeSectionId())
        assertEquals(HomeSectionIds.MUSIC_VIDEOS, shelf("Music videos", ShelfLayout.VIDEO).homeSectionId())
        assertEquals(HomeSectionIds.NEW_MUSIC_VIDEOS, shelf("New music videos", ShelfLayout.VIDEO).homeSectionId())
        assertEquals(HomeSectionIds.TRENDING, shelf("Trending").homeSectionId())
        assertEquals(HomeSectionIds.MUSIC_VIDEOS, shelf("Live performances", ShelfLayout.VIDEO).homeSectionId())
        assertNull(shelf("Quick picks", ShelfLayout.LIST).homeSectionId())
    }

    @Test
    fun `pickSpeedDialShelf prefers Listen again or Speed dial and falls back to Recents, local items, or Quick picks`() {
        val recents = shelf("Recents", ShelfLayout.LIST)
        val listenAgain = shelf("Listen again", ShelfLayout.LIST)
        val speedDial = shelf("Speed dial", ShelfLayout.CARDS)
        val quickPicks = shelf("Quick picks", ShelfLayout.LIST)
        val localItem = ShelfItem(
            title = "Local Hit",
            subtitle = "Local Artist",
            thumbnailUrl = null,
            videoId = "local_1",
            browseId = null,
        )

        assertEquals(
            speedDial,
            pickSpeedDialShelf(
                shelves = listOf(recents, quickPicks, speedDial),
                hiddenHomeSections = emptySet(),
                hideRecents = false,
            ),
        )
        assertEquals(
            listenAgain,
            pickSpeedDialShelf(
                shelves = listOf(recents, quickPicks, listenAgain),
                hiddenHomeSections = emptySet(),
                hideRecents = false,
            ),
        )
        assertEquals(
            recents,
            pickSpeedDialShelf(
                shelves = listOf(recents, quickPicks, listenAgain),
                hiddenHomeSections = setOf(HomeSectionIds.LISTEN_AGAIN),
                hideRecents = false,
            ),
        )
        assertEquals(
            listOf(localItem),
            pickSpeedDialShelf(
                shelves = listOf(recents, quickPicks, listenAgain),
                hiddenHomeSections = setOf(HomeSectionIds.LISTEN_AGAIN),
                hideRecents = true,
                fallbackItems = listOf(localItem),
            )?.items,
        )
        assertEquals(
            quickPicks,
            pickSpeedDialShelf(
                shelves = listOf(recents, quickPicks, listenAgain),
                hiddenHomeSections = setOf(HomeSectionIds.LISTEN_AGAIN),
                hideRecents = true,
            ),
        )
        assertNull(
            pickSpeedDialShelf(
                shelves = emptyList(),
                hiddenHomeSections = emptySet(),
                hideRecents = false,
            ),
        )
    }

    @Test
    fun `organizeHomeEntries hides and reorders customizable sections while keeping fixed shelves in place`() {
        val recents = shelf("Recents", ShelfLayout.LIST)
        val quickPicks = shelf("Quick picks", ShelfLayout.LIST)
        val albums = shelf("Albums & singles")
        val videos = shelf("Music videos", ShelfLayout.VIDEO)
        val trending = shelf("Trending")

        val customOrder = listOf(
            HomeSectionIds.TRENDING,
            HomeSectionIds.FIND_YOUR_MOOD,
            HomeSectionIds.RECENTS,
            HomeSectionIds.TOP_PICKS,
            HomeSectionIds.ALBUMS_SINGLES,
            HomeSectionIds.MUSIC_VIDEOS,
            HomeSectionIds.NEW_MUSIC_VIDEOS,
            HomeSectionIds.LISTEN_AGAIN,
        )

        val organized = organizeHomeEntries(
            shelves = listOf(recents, quickPicks, albums, videos, trending),
            showTopPicks = true,
            showMoods = true,
            hideRecents = false,
            hideVideosFromHome = true,
            hiddenHomeSections = setOf(HomeSectionIds.ALBUMS_SINGLES),
            homeSectionOrder = customOrder,
        )

        assertEquals(
            listOf<HomeFeedEntry>(
                HomeFeedEntry.ShelfItemEntry(trending),
                HomeFeedEntry.FindYourMood,
                HomeFeedEntry.ShelfItemEntry(recents),
                HomeFeedEntry.ShelfItemEntry(quickPicks),
                HomeFeedEntry.TopPicks,
            ),
            organized,
        )
    }
}
