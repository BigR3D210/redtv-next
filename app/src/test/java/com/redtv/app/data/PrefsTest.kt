package com.redtv.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.redtv.app.model.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PrefsTest {
    private lateinit var prefs: Prefs
    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("redtv", 0).edit().clear().commit()
        val values=mutableMapOf<String,String>()
        prefs = Prefs(context,object:TextStore {
            override fun read(name:String)=values[name]
            override fun write(name:String,value:String){values[name]=value}
            override fun remove(name:String){values.remove(name)}
        })
    }
    @Test fun favoriteOfOneProviderDoesNotLeakIntoAnother() {
        prefs.activeProfileId = "a"
        prefs.toggleFavorite("live_12")
        prefs.activeProfileId = "b"
        assertFalse(prefs.isFavorite("live_12"))
        prefs.activeProfileId = "a"
        assertTrue(prefs.isFavorite("live_12"))
    }
    @Test fun searchFindsOtherSectionsAndCustomNamesAndRejectsUnrelatedChannels() {
        val sports=Channel("s","ESPN","https://example.test/s",section=Section.SPORTS)
        val news=Channel("n","News","https://example.test/n",section=Section.LIVE)
        val items=listOf(sports,news)
        assertEquals(listOf(sports),prefs.searchChannels(items," espn "))
        assertTrue(prefs.searchChannels(items,"zzzxxx").isEmpty())
        prefs.setChannelName(news.id,"Local ESPN news")
        assertEquals(items,prefs.searchChannels(items,"ESPN"))
    }
    @Test fun leagueSearchMatchesWholeLeagueNotPiecesOfWords() {
        val items=listOf(
            Channel("nba","NBA TV","https://example.test/a"),
            Channel("nba2","US: NBA2 | HD","https://example.test/b"),
            Channel("bay","Green Bay News","https://example.test/c"),
            Channel("bay2","GreenBay News","https://example.test/h"),
            Channel("wnba","WNBA HD","https://example.test/d"),
            Channel("cat","Spurs vs Lakers","https://example.test/e",category="US | NBA"),
            Channel("nba2k","NBA2K Tournament","https://example.test/f"),
            Channel("nhl","NHL Network","https://example.test/g")
        )
        assertEquals(listOf("nba","nba2","cat"),prefs.searchChannels(items,"NBA").map{it.id})
        assertEquals(listOf("cat"),prefs.searchChannels(items,"NBA Spurs").map{it.id})
        assertEquals(listOf("nhl"),prefs.searchChannels(items,"nhl").map{it.id})
        assertEquals(listOf("bay"),prefs.searchChannels(items,"green ba").map{it.id})
    }
    @Test fun wnbaIsExcludedFromEveryNonBlankSearchEvenWithRenamedChannels() {
        val items=listOf(
            Channel("one","WNBA Basketball","https://example.test/a"),
            Channel("two","Basketball Match","https://example.test/b",category="WNBA HD"),
            Channel("three","Women's National Basketball Association","https://example.test/c"),
            Channel("four","Basketball News","https://example.test/d"),
            Channel("five","W NBA Basketball","https://example.test/e"),
            Channel("six","WNBALEAGUEPASS Basketball","https://example.test/f")
        )
        prefs.setChannelName("one","Basketball")
        prefs.setChannelCategory("two","Sports")
        assertEquals(listOf("four"),prefs.searchChannels(items,"Basketball").map{it.id})
        assertTrue(prefs.searchChannels(items,"WNBA").isEmpty())
        assertEquals(items,prefs.searchChannels(items,""))
    }
    @Test fun resumeIsIndependentBetweenProviders() {
        prefs.activeProfileId = "a"
        prefs.setResumePosition("movie_12", 45000)
        prefs.activeProfileId = "b"
        assertEquals(0L, prefs.resumePosition("movie_12"))
    }
    @Test fun browseCountryRulesDoNotRemoveSearchResults() {
        val au=Channel("au","News Australia","https://example.test/a",category="AU| AUSTRALIA")
        val us=Channel("us","News US","https://example.test/u",category="US| NEWS")
        assertEquals("US",BrowseGroups.country("AT&T ᴿᴬᵂ"))
        assertEquals("US",BrowseGroups.country("USA: SPORTS"))
        assertEquals(listOf(us),prefs.browseChannels(listOf(au,us),Section.LIVE))
        assertEquals(listOf(au,us),prefs.searchChannels(listOf(au,us),"News"))
        prefs.setBrowseGroupHidden(Section.LIVE,us.category,true)
        assertTrue(prefs.browseChannels(listOf(us),Section.LIVE).isEmpty())
        assertEquals(listOf(us),prefs.browseChannels(listOf(us),Section.SPORTS))
    }
    @Test fun sectionSortAndUsPriorityPersistIndependently() {
        prefs.setSectionSort(Section.SPORTS,"za")
        assertEquals("za",prefs.sectionSort(Section.SPORTS))
        assertEquals("custom",prefs.sectionSort(Section.LIVE))
        val ca=Channel("ca","A","https://example.test/a",category="CA| NEWS")
        val us=Channel("us","Z","https://example.test/u",category="US| NEWS")
        assertEquals(listOf(us,ca),prefs.orderedChannels(listOf(ca,us),Section.LIVE))
        prefs.activeProfileId="other"
        assertEquals("custom",prefs.sectionSort(Section.SPORTS))
    }
    @Test fun sportsFavoritesSortFirstButPinsStayOnTop() {
        val a=Channel("a","A","https://example.test/a",category="US| SPORTS")
        val b=Channel("b","B","https://example.test/b",category="US| SPORTS")
        val c=Channel("c","C","https://example.test/c",category="US| SPORTS")
        prefs.toggleFavorite(c.id)
        assertEquals(listOf("c","a","b"),prefs.orderedChannels(listOf(a,b,c),Section.SPORTS).map{it.id})
        assertEquals(listOf("a","b","c"),prefs.orderedChannels(listOf(a,b,c),Section.LIVE).map{it.id})
        prefs.togglePinned(b.id)
        assertEquals(listOf("b","c","a"),prefs.orderedChannels(listOf(a,b,c),Section.SPORTS).map{it.id})
        prefs.setFavoritesFirst(Section.SPORTS,false)
        assertEquals(listOf("b","a","c"),prefs.orderedChannels(listOf(a,b,c),Section.SPORTS).map{it.id})
    }
    @Test fun episodeHistorySurvivesCatalogRemovalAndCompletionClearsResume() {
        prefs.activeProfileId="a"
        val episode=Channel("a:ep_1","Episode one","https://example.test/1",kind=ContentKind.EPISODE)
        prefs.recordPlayback(episode,45000,1000000)
        assertEquals(listOf(episode),prefs.historyChannels())
        assertEquals(listOf(episode.id),prefs.continueIds())
        prefs.recordPlayback(episode,1000000,1000000,true)
        assertEquals(0L,prefs.resumePosition(episode.id))
        assertTrue(prefs.continueIds().isEmpty())
        assertTrue(prefs.watchHistory().single().completed)
    }
    @Test fun hiddenChannelCanBeRecoveredAndReordered() {
        val a=Channel("a","A","https://example.test/a")
        val b=Channel("b","B","https://example.test/b")
        prefs.setHidden(a.id,true);assertTrue(prefs.isHidden(a.id))
        prefs.setHidden(a.id,false);assertFalse(prefs.isHidden(a.id))
        prefs.moveChannel(b.id,-1,listOf(a.id,b.id))
        assertEquals(listOf(b.id,a.id),prefs.orderedChannels(listOf(a,b)).map{it.id})
        prefs.setChannelName(a.id,"My news")
        assertEquals("My news",prefs.displayChannel(a).name)
    }
}
