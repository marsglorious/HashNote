package com.marsglorious.blacknote.real

import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.data.NoteRepository
import com.marsglorious.blacknote.viewmodel.SortMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Search through the real view model (setQuery), real SQLite index and real files.
 * Notes are padded so the matching word sits past the 180-character preview: that is how
 * most real notes look, and it forces the body search path (the index), not just the preview.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchTest : RealStackTest() {

    private val pad = "Filler line that says nothing in particular.\n".repeat(6)

    /** A note whose [words] appear only deep in the body (not in title or preview). */
    private fun deep(rel: String, words: String, mtime: Long = OLD) = put(rel, pad + words + "\n", mtime)

    @Test fun findsTitlePreviewAndDeepBodyMatches() = test {
        put("Zebra facts.md", "stripes", OLD)
        put("Animals.md", "zebra in the preview", OLD - 1000)
        deep("Safari.md", "we saw a zebra", OLD - 2000)
        put("Other.md", "nothing", OLD - 3000)
        val vm = newVm(); load(vm)
        assertEquals(setOf("Zebra facts", "Animals", "Safari"), search(vm, "zebra").toSet())
    }

    @Test fun partialWord_matches() = test {
        deep("Shop.md", "groceries for sunday")
        val vm = newVm(); load(vm)
        assertEquals(listOf("Shop"), search(vm, "groc"))
    }

    @Test fun caseInsensitive_ascii() = test {
        deep("Shop.md", "GROCERIES for sunday")
        put("Title.md", "Milk", OLD - 1)
        val vm = newVm(); load(vm)
        assertEquals(listOf("Shop"), search(vm, "groceries"))
        assertEquals(listOf("Title"), search(vm, "MILK"))
    }

    // Passes on the JVM. Android's own SQLite may differ (LIKE folds only ASCII case by
    // default), so the phone self test repeats this check against the real database.
    @Test fun caseInsensitive_accentedLettersInBody() = test {
        deep("Trip.md", "Lunch at CAFÉ Ärger")
        val vm = newVm(); load(vm)
        assertEquals(listOf("Trip"), search(vm, "café"))
        assertEquals(listOf("Trip"), search(vm, "ärger"))
    }

    @Test fun accentsAndEmojiInTitleAndBody_areFound() = test {
        put("Café notes.md", "x", OLD)
        deep("Party.md", "bring 🍕 and 🎂")
        put("日記.md", "今日は晴れ", OLD - 5)
        val vm = newVm(); load(vm)
        assertEquals(listOf("Café notes"), search(vm, "café"))
        assertEquals(listOf("Party"), search(vm, "🍕"))
        assertEquals(listOf("日記"), search(vm, "晴れ"))
    }

    @Test fun hashtagQuery_findsTaggedNotes() = test {
        deep("Tagged.md", "call the plumber #todo")
        deep("Other.md", "todolist word but no tag", OLD - 10)
        val vm = newVm(); load(vm)
        assertEquals(listOf("Tagged"), search(vm, "#todo"))
        assertEquals(setOf("Tagged", "Other"), search(vm, "todo").toSet())
    }

    @Test fun punctuationInQuery_isMatchedLiterally() = test {
        deep("Mail.md", "write to bob@example.com about Q3-plan (draft)")
        val vm = newVm(); load(vm)
        assertEquals(listOf("Mail"), search(vm, "bob@example.com"))
        assertEquals(listOf("Mail"), search(vm, "Q3-plan"))
        assertEquals(listOf("Mail"), search(vm, "(draft)"))
        assertEquals(emptyList<String>(), search(vm, "100%"))
        assertEquals(emptyList<String>(), search(vm, "a_b"))
    }

    @KnownBug("Several words match notes containing ANY of the words, so 'milk eggs' also lists notes that only mention milk")
    @Test fun multipleWords_matchNotesWithAllWords() = test {
        deep("Both.md", "need eggs and also milk")
        deep("MilkOnly.md", "milk only", OLD + 10)
        deep("EggsOnly.md", "eggs only", OLD + 20)
        val vm = newVm(); load(vm)
        assertEquals(listOf("Both"), search(vm, "milk eggs"))
    }

    @Test fun multipleWords_wordsInAnyOrderStillFindTheNote() = test {
        deep("Both.md", "need eggs and also milk")
        val vm = newVm(); load(vm)
        assertTrue(search(vm, "milk eggs").contains("Both"))
    }

    @KnownBug("Results are ordered by date, not by how well they match: a note titled 'Paris' is listed below newer notes that mention Paris once")
    @Test fun bestMatchFirst_titleMatchBeatsPassingMention() = test {
        put("Paris.md", "Trip planning: hotels, trains, museums", OLDER)
        for (i in 1..5) deep("Note $i.md", "passing mention of paris", OLD + i)
        val vm = newVm(); load(vm)
        assertEquals("Paris", search(vm, "paris").first())
    }

    @KnownBug("Body-only matches are capped at 200 by the index, so common words miss most notes in a large folder")
    @Test fun commonWord_findsEveryMatchingNote_notJust200() = test {
        for (i in 0 until 300) deep("N$i.md", "the meeting went fine $i", OLD + i)
        val vm = newVm(); load(vm)
        assertEquals(300, search(vm, "meeting").size)
    }

    // ── results after changes ────────────────────────────────────────────────

    @Test fun resultsAfterEdit_newWordIsFound_oldWordIsNot() = test {
        deep("Pets.md", "we have a cat")
        val vm = newVm(); load(vm)
        open(vm, "Pets.md")
        setBody(vm, pad + "we have a dog\n")
        close(vm)
        assertEquals(listOf("Pets"), search(vm, "dog"))
        assertEquals(emptyList<String>(), search(vm, "cat"))
    }

    @Test fun resultsAfterAutosave_beforeClose_areFresh() = test {
        deep("Pets.md", "we have a cat")
        val vm = newVm(); load(vm)
        open(vm, "Pets.md")
        setBody(vm, pad + "we have a parrot\n")
        advanceTimeBy(700); advanceUntilIdle()
        assertEquals("autosave updates the index", listOf(file("Pets.md").absolutePath), index.query("parrot", 10u).map { it.path })
        vm.closeEditor(); advanceUntilIdle()
        assertEquals(listOf("Pets"), search(vm, "parrot"))
    }

    @Test fun resultsAfterRename_newTitleFound_oldTitleGone() = test {
        put("Draft.md", "body text", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Draft.md"); setTitle(vm, "Final report"); close(vm)
        assertEquals(listOf("Final report"), search(vm, "final"))
        assertEquals(emptyList<String>(), search(vm, "draft"))
    }

    @Test fun resultsAfterDeleteAndRestore() = test {
        deep("Gone.md", "unique-word-xyz")
        val vm = newVm(); load(vm)
        val n = vm.note("Gone.md")
        vm.deleteToTrash(n.path, n.parent); advanceUntilIdle()
        assertEquals(emptyList<String>(), search(vm, "unique-word-xyz"))
        vm.setQuery(""); advanceUntilIdle()
        vm.restoreFromTrash(file("Trash/Gone.md").absolutePath); advanceUntilIdle()
        assertEquals(listOf("Gone"), search(vm, "unique-word-xyz"))
    }

    @KnownBug("The search index is never refreshed for notes changed outside the app: new words are not found, removed words still are")
    @Test fun staleIndex_externalEditIsSearchableAfterRefresh() = test {
        deep("Sync.md", "old-secret-word")
        val vm = newVm(); load(vm)
        deep("Sync.md", "new-secret-word", OLD + 60_000)
        vm.refreshTree(); advanceUntilIdle()
        assertEquals(listOf("Sync"), search(vm, "new-secret-word"))
        assertEquals(emptyList<String>(), search(vm, "old-secret-word"))
    }

    @Test fun indexSurvivesRestart_searchWorksBeforeTheFolderScanFinishes() = test {
        deep("Deep.md", "kumquat")
        val vm = newVm(); load(vm)
        kill(vm); restartStack()
        val vm2 = newVm(); startApp(vm2)
        assertEquals(listOf("Deep"), search(vm2, "kumquat"))
    }

    // ── search stays applied while the list changes underneath ──────────────

    @KnownBug("While searching, any list update (background refresh, pin, sort change) replaces the results with ALL notes, but the search box still shows the query")
    @Test fun searchStaysFiltered_afterBackgroundRefresh() = test {
        put("Apple.md", "fruit", OLD)
        put("Carrot.md", "vegetable", OLD - 1)
        val vm = newVm(); load(vm)
        assertEquals(listOf("Apple"), search(vm, "apple"))
        vm.refreshTree(); advanceUntilIdle()
        assertEquals("apple", vm.uiState.value.query)
        assertEquals(listOf("Apple"), vm.visibleTitles())
    }

    @KnownBug("Opening a search result and going back shows ALL notes while the search box still shows the query")
    @Test fun searchStaysFiltered_afterOpeningAResultAndGoingBack() = test {
        put("Apple.md", "fruit", OLD)
        put("Carrot.md", "vegetable", OLD - 1)
        val vm = newVm(); load(vm)
        search(vm, "apple")
        open(vm, "Apple.md"); typeBody(vm, " is tasty"); close(vm)
        assertEquals("apple", vm.uiState.value.query)
        assertEquals(listOf("Apple"), vm.visibleTitles())
    }

    @KnownBug("Pinning a note or changing the sort order during a search shows ALL notes")
    @Test fun searchStaysFiltered_afterPinOrSortChange() = test {
        put("Apple.md", "fruit", OLD)
        put("Carrot.md", "vegetable", OLD - 1)
        val vm = newVm(); load(vm)
        search(vm, "apple")
        vm.togglePin(file("Apple.md").absolutePath); runCurrent()
        assertEquals(listOf("Apple"), vm.visibleTitles())
        vm.setSortMode(SortMode.TITLE_ASC); runCurrent()
        assertEquals(listOf("Apple"), vm.visibleTitles())
    }

    @KnownBug("Deleting a search result makes the list show ALL notes afterwards (same cause: list updates ignore the active search)")
    @Test fun deletingAResultDuringSearch_removesOnlyThatResult() = test {
        put("Apple.md", "fruit", OLD)
        put("Apple pie.md", "dessert", OLD - 1)
        put("Carrot.md", "vegetable", OLD - 2)
        val vm = newVm(); load(vm)
        search(vm, "apple")
        val n = vm.note("Apple.md")
        vm.deleteToTrash(n.path, n.parent); runCurrent()
        assertEquals(listOf("Apple pie"), vm.visibleTitles())
    }

    // ── typing fast / late results / clearing ────────────────────────────────

    @Test fun fastTyping_onlyFinalQueryResultsAreShown() = test {
        put("Milk.md", "dairy", OLD)
        put("Mint.md", "herb", OLD - 1)
        put("Mixer.md", "tool", OLD - 2)
        val vm = newVm(); load(vm)
        for (q in listOf("m", "mi", "mil", "milk")) { vm.setQuery(q); advanceTimeBy(30); runCurrent() }
        advanceUntilIdle()
        assertEquals(listOf("Milk"), vm.visibleTitles())
        assertEquals(setOf(file("Milk.md").absolutePath), vm.uiState.value.searchHighlights.keys)
    }

    @Test fun slowOldSearchArrivingLate_doesNotOverwriteNewResults() = test {
        put("Milk.md", "dairy", OLD)
        put("Mint.md", "herb", OLD - 1)
        // The real repository, with extra latency: short (early) queries take longest.
        val slow = object : NoteRepository(app, index, fs, dispatcher, dispatcher) {
            override suspend fun search(query: String, fallback: List<Note>, limit: Int): List<Note> {
                delay(if (query.length < 3) 2_000 else 10)
                return super.search(query, fallback, limit)
            }
        }
        val vm = newVm(slow); load(vm)
        vm.setQuery("mi"); advanceTimeBy(150); runCurrent()   // "mi" is stuck in the slow search
        vm.setQuery("mil"); advanceUntilIdle()
        assertEquals(listOf("Milk"), vm.visibleTitles())
    }

    @Test fun clearingSearch_restoresFullListInNormalOrder_andClearsHighlights() = test {
        put("A.md", "alpha", OLD + 2)
        put("B.md", "beta", OLD + 1)
        put("Folder/C.md", "gamma", OLD)
        val vm = newVm(); load(vm)
        val before = vm.visibleTitles()
        search(vm, "beta")
        vm.setQuery(""); advanceUntilIdle()
        assertEquals(before, vm.visibleTitles())
        assertTrue(vm.uiState.value.searchHighlights.isEmpty())
    }

    @Test fun whitespaceOnlyQuery_actsLikeEmpty() = test {
        put("A.md", "alpha", OLD)
        val vm = newVm(); load(vm)
        assertEquals(listOf("A"), search(vm, "   "))
    }

    @Test fun searchFindsNotesInsideCollapsedFolders() = test {
        deep("Work/Report.md", "quarterly numbers")
        val vm = newVm(); load(vm)
        assertTrue("collapsed folder hides it normally", vm.visibleTitles().isEmpty())
        assertEquals(listOf("Report"), search(vm, "quarterly"))
    }

    @Test fun trashedNotes_neverAppearInResults() = test {
        deep("Trash/Old.md", "zebra")
        deep("Live.md", "zebra")
        val vm = newVm(); load(vm)
        assertEquals(listOf("Live"), search(vm, "zebra"))
    }

    @Test fun highlights_markTheMatchedCharacters() = test {
        put("Sourdough.md", "Feed the starter tonight", OLD)
        val vm = newVm(); load(vm)
        search(vm, "dough")
        val (title, _) = vm.uiState.value.searchHighlights.getValue(file("Sourdough.md").absolutePath)
        assertEquals(listOf(4, 5, 6, 7, 8), title)
    }
}
