package com.redtv.app.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.Lifecycle
import com.redtv.app.R
import com.redtv.app.data.ContentRepository
import com.redtv.app.data.Identity
import com.redtv.app.data.Prefs
import com.redtv.app.data.BrowseGroups
import com.redtv.app.data.SportsNow
import com.redtv.app.databinding.ActivityMainBinding
import com.redtv.app.model.*
import com.redtv.app.net.RoomSyncClient
import com.redtv.app.net.Updater
import kotlinx.coroutines.*

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var adapter: ChannelAdapter
    private val sections = listOf(Section.LIVE, Section.MOVIES, Section.SERIES, Section.SPORTS, "fav", "continue", "history", "hidden")
    private val labels = listOf("Live TV", "Movies", "Series", "Sports", "Favorites", "Continue", "History", "Hidden")
    private var section = Section.LIVE
    private var category = "All"
    private var displayed = emptyList<Channel>()
    private var catalog = emptyList<Channel>()
    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var categoryJob: Job? = null
    private var sportsRefreshJob: Job? = null
    private fun defaultCategory()=if(section==Section.SPORTS)SportsNow.LIVE_NOW else "All"
    private var loadGeneration = 0
    private var focusedId: String? = null
    private var returnFocusPending=false
    private var previewChannelId:String?=null
    private var resumeRefresh = false
    private var previewJob: Job? = null
    private var previewEngine: PlaybackEngine? = null
    /** In-place multiview picking: OK checks channels in the current section, MENU watches, BACK cancels. */
    private val multiPick=linkedSetOf<String>()
    private var multiPicking=false
    private val pickBack=object:androidx.activity.OnBackPressedCallback(false){override fun handleOnBackPressed(){exitMultiPick()}}
    private fun stopPreview() {
        previewChannelId=null
        previewJob?.cancel(); previewJob=null
        b.previewPlayer.player=null
        previewEngine?.release(); previewEngine=null
        b.previewBox.visibility=View.GONE
    }
    private fun preview(ch: Channel?) {
        if(!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus())return
        if(ch!=null && previewChannelId==ch.id && (previewEngine!=null || previewJob?.isActive==true))return
        stopPreview()
        if(!prefs.channelPreview || ch == null || ch.kind != ContentKind.LIVE) return
        previewChannelId=ch.id
        previewJob=lifecycleScope.launch {
            delay(700)
            b.previewBox.visibility=View.VISIBLE
            val now=ContentRepository.nowAndNext(ch.epgChannelId).first?.title
            val title=listOfNotNull(ch.name,now).joinToString("\n")
            b.previewTitle.text=title
            val engine=PlaybackEngine(this@MainActivity,prefs,{ message ->
                b.previewTitle.text=if(message == null) title else "$title\n$message"
            },recordHistory=false)
            previewEngine=engine
            engine.player.volume=0f
            b.previewPlayer.player=engine.player
            engine.play(ch)
        }
    }
    private fun channelFocused(ch:Channel?) {
        if(ch!=null){focusedId=ch.id;preview(ch)}
        else b.channelGrid.post {if(!b.channelGrid.hasFocus())stopPreview()}
    }
    private fun previewFocusedTile() {
        val view=currentFocus ?: return
        val holder=b.channelGrid.findContainingViewHolder(view) ?: return
        adapter.channelAt(holder.bindingAdapterPosition)?.let {channelFocused(it)}
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(::b.isInitialized) {
            if(hasFocus)b.channelGrid.post {previewFocusedTile()} else stopPreview()
        }
    }
    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = runCatching { contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                if(it.moveToFirst()) it.getString(0) else null
            } }.getOrNull() ?: "Local video"
            playItems(listOf(Channel("direct_"+Identity.hash(uri.toString()),name,uri.toString(),kind=ContentKind.MOVIE)),0)
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs=Prefs(this); ContentRepository.initialize(this)
        b=ActivityMainBinding.inflate(layoutInflater); setContentView(b.root)
        section=state?.getString("section") ?: Section.LIVE
        category=state?.getString("category") ?: defaultCategory()
        focusedId=state?.getString("focus")
        adapter=ChannelAdapter(prefs,{ch,_->openItem(ch)},::contextMenu,::channelFocused)
        onBackPressedDispatcher.addCallback(this,pickBack)
        intent.getStringExtra(EXTRA_MULTI_WITH)?.let {intent.removeExtra(EXTRA_MULTI_WITH);startMultiPick(it)}
        b.channelGrid.layoutManager=GridLayoutManager(this,4)
        b.channelGrid.adapter=adapter
        b.categoryList.layoutManager=LinearLayoutManager(this)
        b.sectionList.layoutManager=LinearLayoutManager(this,LinearLayoutManager.HORIZONTAL,false)
        val tabs=CategoryAdapter(labels,R.layout.item_section) { index ->
            val selected=sections[index]
            if(section!=selected) { section=selected;category=defaultCategory();focusedId=null; rebuildCategories() }
        }
        b.sectionList.adapter=tabs; tabs.setSelected(sections.indexOf(section).coerceAtLeast(0))
        b.btnSettings.text="Tools";b.btnSettings.setOnClickListener { toolsMenu() }
        b.btnSources.setOnClickListener { sources() }
        b.btnGuide.setOnClickListener { startActivity(Intent(this,GuideActivity::class.java)) }
        b.search.addTextChangedListener(object:TextWatcher {
            override fun afterTextChanged(s:Editable?) { applyFilter(true,s?.toString().orEmpty()) }
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int) {}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {}
        })
        b.search.setOnEditorActionListener { _, action, event ->
            if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH || event?.keyCode==android.view.KeyEvent.KEYCODE_ENTER) {
                applyFilter()
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(b.search.windowToken,0)
                b.channelGrid.requestFocus()
                true
            } else false
        }
        b.search.setOnFocusChangeListener { _, focused ->
            if(focused) stopPreview() else applyFilter()
        }
        load()
    }
    override fun onResume() {
        super.onResume()
        if(!::b.isInitialized)return
        if(ContentRepository.dirty) {ContentRepository.dirty=false;load()}
        else if(resumeRefresh) { rebuildCategories();resumeRefresh=false }
        sportsRefreshJob?.cancel()
        sportsRefreshJob=lifecycleScope.launch {
            delay(5_000);checkSportsAlerts()
            while(isActive){delay(30_000);checkSportsAlerts();if(section==Section.SPORTS && category==SportsNow.LIVE_NOW && b.search.text.isNullOrBlank())applyFilter()}
        }
    }
    override fun onPause() { sportsRefreshJob?.cancel();stopPreview();resumeRefresh=true;super.onPause() }
    override fun onSaveInstanceState(out:Bundle) {
        out.putString("section",section);out.putString("category",category);out.putString("focus",focusedId)
        super.onSaveInstanceState(out)
    }
    private fun load() {
        loadJob?.cancel();filterJob?.cancel();categoryJob?.cancel()
        val generation=++loadGeneration
        ContentRepository.dirty=false
        b.progress.visibility=View.VISIBLE
        loadJob=lifecycleScope.launch {
            try {
                val cached=withContext(Dispatchers.IO) {ContentRepository.restore(prefs)}
                if(generation!=loadGeneration)return@launch
                catalog=ContentRepository.allChannels()
                rebuildCategories()
                updateMultiTitle()
                if(!prefs.hasSource()) {showEmpty("Your player, your library. Add a source, or use Tools to open a link or local video.");return@launch}
                if(cached)b.progress.visibility=View.GONE
                ContentRepository.reload(prefs)
                if(generation!=loadGeneration)return@launch
                catalog=ContentRepository.allChannels();rebuildCategories();b.progress.visibility=View.GONE
                try { ContentRepository.refreshEpg(prefs);if(generation==loadGeneration)applyFilter() }
                catch(e:CancellationException){throw e}
                catch(_:Exception){toast("Channels loaded. Guide is unavailable; refresh later.")}
            } catch(e:CancellationException){throw e}
            catch(_:Exception) {
                if(catalog.isEmpty())showEmpty("Couldn't refresh this source. Check the connection in Sources or try Refresh.")
                else toast("Couldn't refresh. Showing your saved library.")
            } finally {if(generation==loadGeneration)b.progress.visibility=View.GONE}
        }
    }
    private fun rebuildCategories() {
        categoryJob?.cancel()
        val selectedSection=section;val snapshot=catalog
        (b.channelGrid.layoutManager as GridLayoutManager).spanCount=if(section==Section.MOVIES || section==Section.SERIES)5 else 4
        applyFilter()
        categoryJob=lifecycleScope.launch {
            val categories=withContext(Dispatchers.Default) {
                if(selectedSection !in sections.take(4))listOf("All") else {
                    val hidden=prefs.hidden()
                    val items=prefs.browseChannels(prefs.displayChannels(snapshot.filter {it.section==selectedSection && it.id !in hidden}),selectedSection)
                    val groups=items.map {it.category}.distinct().sorted()
                    val shortcuts=if(selectedSection==Section.SPORTS)listOf(SportsNow.LIVE_NOW,SportsNow.PPV,SportsNow.PROVIDER_LIVE,"All") else listOf("All")
                    shortcuts+if(prefs.usFirst(selectedSection))groups.sortedBy {if(BrowseGroups.country(it)=="US")0 else 1} else groups
                }
            }
            if(category !in categories){category=defaultCategory();applyFilter()}
            val categoriesAdapter=CategoryAdapter(categories) {idx->
                if(category!=categories[idx]){category=categories[idx];focusedId=null;applyFilter()}
            }
            categoriesAdapter.setSelected(categories.indexOf(category))
            b.categoryList.adapter=categoriesAdapter
        }
    }
    private fun applyFilter(debounce:Boolean=false,searchText:String=b.search.text.toString()) {
        filterJob?.cancel()
        val selectedSection=section;val selectedCategory=category;val query=searchText.trim()
        val snapshot=catalog
        filterJob=lifecycleScope.launch {
            if(debounce)delay(180)
            val prepared=withContext(Dispatchers.Default) {
                val history=if(query.isBlank() && selectedSection in listOf("fav","hidden","history","continue")) prefs.historyChannels() else emptyList()
                val hidden=prefs.hidden()
                var items=if(query.isNotBlank()) prefs.searchChannels(snapshot,query) else when(selectedSection) {
                    "fav" -> {val favorites=prefs.favorites();(snapshot+history).distinctBy {it.id}.filter {it.id in favorites}}
                    "hidden" -> (snapshot+history).distinctBy {it.id}.filter {it.id in hidden}
                    "history" -> history
                    "continue" -> {val ids=prefs.continueIds().toSet();history.filter {it.id in ids}}
                    else -> snapshot.filter {it.section==selectedSection}
                }
                if(selectedSection!="hidden")items=items.filterNot {it.id in hidden}
                items=prefs.displayChannels(items)
                if(query.isBlank()) {
                    if(selectedSection in sections.take(4))items=prefs.browseChannels(items,selectedSection)
                    items=when {
                        selectedSection==Section.SPORTS && selectedCategory==SportsNow.LIVE_NOW -> {
                            val now=System.currentTimeMillis()
                            items.filter {SportsNow.isLiveNow(it,ContentRepository.nowAndNext(it.epgChannelId).first,now)}
                        }
                        selectedSection==Section.SPORTS && selectedCategory==SportsNow.PPV -> items.filter {SportsNow.isPpv(it)}
                        selectedSection==Section.SPORTS && selectedCategory==SportsNow.PROVIDER_LIVE -> items.filter {SportsNow.providerLive(it)}
                        selectedCategory!="All" -> items.filter {it.category==selectedCategory}
                        else -> items
                    }
                }
                if(selectedSection!="history" && selectedSection!="continue")items=prefs.orderedChannels(items,selectedSection)
                if(prefs.hideDuplicates && selectedSection!="hidden")items=items.distinctBy {it.name.lowercase()}
                ensureActive()
                val rows=adapter.prepareRows(items)
                items to if(selectedSection==Section.SPORTS && selectedCategory==SportsNow.LIVE_NOW && query.isBlank())
                    rows.map {it.copy(subtitle=(if(SportsNow.isPpv(it.channel))"LIVE • PPV • " else "LIVE • ")+it.subtitle)} else rows
            }
            val result=prepared.first
            val restoreFocus=returnFocusPending || b.channelGrid.hasFocus()
            val id=focusedId
            displayed=result;adapter.submitList(prepared.second)
            if(restoreFocus && result.isNotEmpty()) {
                val position=adapter.indexOfId(id.orEmpty()).takeIf {it>=0} ?: 0
                b.channelGrid.doOnNextLayout {
                    if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        b.channelGrid.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
                        returnFocusPending=false
                        previewFocusedTile()
                    }
                }
                b.channelGrid.scrollToPosition(position)
                b.channelGrid.requestLayout()
            } else if(result.isEmpty() && returnFocusPending) {
                returnFocusPending=false
                b.categoryList.post {b.categoryList.getChildAt(0)?.requestFocus() ?: b.search.requestFocus()}
            }
            if(previewChannelId!=null && result.none {it.id==previewChannelId})stopPreview()
            if(result.isEmpty())showEmpty(if(query.isNotBlank()) "No matches for \"$query\" in your library." else if(selectedSection==Section.SPORTS && category==SportsNow.LIVE_NOW)
                "No live events confirmed by the guide right now. Try PPV / event channels or Provider live (unverified). Tools → Refresh library and guide updates listings." else when(selectedSection) {
                "hidden" -> "No hidden channels. Long-press OK on a channel to manage it."
                "history" -> "Your watch history appears here after playback starts."
                "continue" -> "Movies and episodes in progress will appear here."
                "fav" -> "Long-press OK on a channel to add it to Favorites."
                else -> if(prefs.hasSource())"No matches in this category." else "Add a source, or open a link or video from Tools."
            }) else b.emptyState.visibility=View.GONE
        }
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent);setIntent(intent)
        intent.getStringExtra(EXTRA_MULTI_WITH)?.let {intent.removeExtra(EXTRA_MULTI_WITH);startMultiPick(it)}
    }
    override fun onKeyDown(keyCode:Int,event:android.view.KeyEvent?):Boolean {
        if(multiPicking && (keyCode==android.view.KeyEvent.KEYCODE_MENU || keyCode==android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)){watchMultiPick();return true}
        return super.onKeyDown(keyCode,event)
    }
    private fun startMultiPick(firstId:String?) {
        multiPicking=true;multiPick.clear();firstId?.let {multiPick.add(it)}
        pickBack.isEnabled=true;adapter.setPicked(multiPick.toList());updateMultiTitle()
        toast(if(firstId!=null)"Multiview: your channel is the main view. Press OK on up to 3 more, then MENU to watch." else "Multiview: press OK on 2 to 4 channels, then MENU to watch. BACK cancels.")
    }
    private fun exitMultiPick() {
        multiPicking=false;multiPick.clear();pickBack.isEnabled=false;adapter.setPicked(emptyList());updateMultiTitle()
    }
    private fun toggleMultiPick(ch:Channel) {
        if(ch.isSeries || ch.streamUrl.isBlank()){toast("Pick live channels or videos for multiview.");return}
        if(ch.id in multiPick)multiPick.remove(ch.id)
        else if(multiPick.size<4)multiPick.add(ch.id)
        else {toast("Up to 4 channels. Press OK on a checked one to remove it.");return}
        adapter.setPicked(multiPick.toList());updateMultiTitle()
        if(multiPick.size==4)toast("4 selected. Press MENU to watch.")
    }
    private fun updateMultiTitle() {
        b.title.text=if(multiPicking)"Multiview • ${multiPick.size} selected • OK picks • MENU watches • BACK cancels" else "Red TV Next"
    }
    /** Opens multiview. The section on screen goes along so "Add channel" can pick from it. */
    private fun watchMultiPick() {
        val chosen=multiPick.mapNotNull {id->displayed.firstOrNull {it.id==id} ?: ContentRepository.channelById(id)}
        if(chosen.size<2){toast("Select at least two channels.");return}
        exitMultiPick()
        launchMultiview(chosen,null)
    }
    private fun launchMultiview(chosen:List<Channel>,layout:String?) {
        val pool=displayed.filter {!it.isSeries && it.streamUrl.isNotBlank()}.take(3000)
        val poolTitle=category
        returnFocusPending=true;stopPreview()
        lifecycleScope.launch {
            // Pool first: the last queue created stays in memory, and that should be the chosen channels.
            val poolKey=withContext(Dispatchers.IO){ContentRepository.createQueue(this@MainActivity,pool)}
            val key=withContext(Dispatchers.IO){ContentRepository.createQueue(this@MainActivity,chosen)}
            val open=Intent(this@MainActivity,MultiViewActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE,key)
                .putExtra(MultiViewActivity.EXTRA_PANES,chosen.size).putExtra(MultiViewActivity.EXTRA_POOL,poolKey).putExtra(MultiViewActivity.EXTRA_POOL_TITLE,poolTitle)
            if(layout!=null)open.putExtra(MultiViewActivity.EXTRA_LAYOUT,layout)
            startActivity(open)
        }
    }
    /** Tools > Multiview: saved presets open in one click; otherwise pick channels in place. */
    private fun multiviewMenu() {
        val presets=MultiviewPresets.all(this)
        if(presets.isEmpty()){startMultiPick(null);return}
        val labels=listOf("Pick channels here")+presets.map {"▶ ${it.name} (${it.ids.size})"}+listOf("Delete a preset")
        AlertDialog.Builder(this).setTitle("Multiview").setItems(labels.toTypedArray()){_,n->
            when {
                n==0 -> startMultiPick(null)
                n<=presets.size -> {
                    val p=presets[n-1]
                    val chosen=p.ids.mapNotNull {id->catalog.firstOrNull {it.id==id} ?: ContentRepository.channelById(id)}
                    if(chosen.size<2)toast("Most channels in \"${p.name}\" aren't in your current source.")
                    else {if(chosen.size<p.ids.size)toast("${p.ids.size-chosen.size} channel(s) in this preset are missing from your source.");launchMultiview(chosen,p.layout)}
                }
                else -> AlertDialog.Builder(this).setTitle("Delete preset").setItems(presets.map {it.name}.toTypedArray()){_,d->
                    MultiviewPresets.delete(this,presets[d].name);toast("Deleted \"${presets[d].name}\".")
                }.setNegativeButton("Cancel",null).show()
            }
        }.setNegativeButton("Cancel",null).show()
    }
    /** Pops a notice when a starred Sports channel goes live. First check sums up what's already live. */
    private val alertedLive=mutableSetOf<String>()
    private var sportsAlertsPrimed=false
    private fun checkSportsAlerts() {
        if(!prefs.sportsAlerts || catalog.isEmpty())return
        val favorites=prefs.favorites();if(favorites.isEmpty())return
        val now=System.currentTimeMillis()
        val live=catalog.filter {it.section==Section.SPORTS && it.id in favorites}.mapNotNull {ch->
            val programme=ContentRepository.nowAndNext(ch.epgChannelId).first
            if(SportsNow.isLiveNow(ch,programme,now))Triple(ch,programme,ch.id+":"+(programme?.startMillis ?: 0L)) else null
        }
        val fresh=live.filter {alertedLive.add(it.third)}
        if(!sportsAlertsPrimed){
            sportsAlertsPrimed=true
            if(fresh.size>1){toast("🔴 ${fresh.size} of your starred sports channels are live now. See Sports › Live now.");return}
        }
        fresh.take(2).forEach {(ch,programme,_)->toast("🔴 Live now: ${prefs.displayChannel(ch).name}"+(programme?.title?.let {" • $it"} ?: ""))}
    }
    private fun openItem(ch:Channel) {
        if(multiPicking){toggleMultiPick(ch);return}
        focusedId=ch.id
        if(ch.isSeries) {
            startActivity(Intent(this,SeriesActivity::class.java).putExtra(SeriesActivity.EXTRA_SERIES_ID,ch.id).putExtra(SeriesActivity.EXTRA_TITLE,ch.name))
        } else if(ch.isVod) details(ch)
        else playItems(displayed.filterNot {it.isSeries},displayed.filterNot {it.isSeries}.indexOfFirst {it.id==ch.id})
    }
    private fun details(ch:Channel) {
        val pos=prefs.resumePosition(ch.id)
        val buttons=if(pos>10000)arrayOf("Resume at ${pos/60000} min","Play from beginning","Manage") else arrayOf("Play","Manage")
        val message=listOfNotNull(ch.description,ch.durationSeconds?.let {"${it/60} minutes"},ch.category).joinToString("\n\n")
        AlertDialog.Builder(this).setTitle(ch.name).setMessage(message).setPositiveButton(buttons[0]){_,_->playVod(ch)}
            .setNeutralButton(if(pos>10000)"Start over" else "Manage"){_,_->
                if(pos>10000){prefs.setResumePosition(ch.id,0);playVod(ch)}else contextMenu(ch)
            }.setNegativeButton("Back",null).show()
    }
    private fun playVod(ch:Channel) {
        if(ch.kind!=ContentKind.EPISODE || ch.seriesId==null || ch.providerId!=prefs.activeProfileId){playItems(listOf(ch),0);return}
        lifecycleScope.launch {
            val episodes=try{ContentRepository.loadEpisodes(ch.seriesId)}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
            val index=episodes.indexOfFirst{it.id==ch.id}
            if(index>=0)playItems(episodes,index)else playItems(listOf(ch),0)
        }
    }
    private fun playItems(items:List<Channel>,index:Int,multi:Int=0) {
        if(items.isEmpty())return
        returnFocusPending=true
        stopPreview()
        lifecycleScope.launch {
            val key=withContext(Dispatchers.IO){ContentRepository.createQueue(this@MainActivity,items)}
            startActivity(Intent(this@MainActivity,if(multi>0)MultiViewActivity::class.java else PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_QUEUE,key).putExtra(PlayerActivity.EXTRA_INDEX,index.coerceAtLeast(0)).putExtra(MultiViewActivity.EXTRA_PANES,multi))
        }
    }
    private fun contextMenu(ch:Channel) {
        val quick=!(prefs.isFavorite(ch.id) && prefs.isPinned(ch.id))
        val items=(if(quick)arrayOf("★ Favorite + pin to top") else emptyArray<String>())+arrayOf(if(prefs.isFavorite(ch.id))"Remove favorite" else "Add favorite",
            if(prefs.isPinned(ch.id))"Unpin" else "Pin to top",
            if(prefs.isHidden(ch.id))"Unhide" else "Hide",
            "Rename","Change category","Move earlier","Move later","Play now","Remove from history","Mark watched")
        AlertDialog.Builder(this).setTitle(ch.name).setItems(items){_,which->
            when(if(quick)which-1 else which) {
                -1->{if(!prefs.isFavorite(ch.id))prefs.toggleFavorite(ch.id);if(!prefs.isPinned(ch.id))prefs.togglePinned(ch.id)}
                0->prefs.toggleFavorite(ch.id)
                1->prefs.togglePinned(ch.id)
                2->prefs.toggleHidden(ch.id)
                3->{textInput("Channel name",ch.name){prefs.setChannelName(ch.id,it);rebuildCategories()};return@setItems}
                4->{textInput("Category",ch.category){prefs.setChannelCategory(ch.id,it);rebuildCategories()};return@setItems}
                5->{prefs.moveChannel(ch.id,-1,displayed.map {it.id});prefs.setSectionSort(section,"custom")}
                6->{prefs.moveChannel(ch.id,1,displayed.map {it.id});prefs.setSectionSort(section,"custom")}
                7->{if(!ch.isSeries)playItems(listOf(ch),0)}
                8->prefs.removeHistory(ch.id)
                9->{if(ch.isVod)prefs.recordPlayback(ch,0,0,true)}
            };rebuildCategories()
        }.show()
    }
    private fun toolsMenu() {
        val options=arrayOf("Open a link","Open a local video / USB","Edit from laptop or phone","Multiview","Join another TV","Sort this section",
            "Refresh library and guide","Playback preferences","Clear watch history","Check for updates","About Red TV","Hide groups from browsing")
        AlertDialog.Builder(this).setTitle("Your player").setItems(options){_,n->when(n) {
            0->textInput("Play a video link","https://"){url->
                val parsed=runCatching {java.net.URI(url.trim())}.getOrNull()
                if(parsed?.scheme !in listOf("http","https") || parsed?.host==null)toast("Enter a complete http or https video URL.")
                else AlertDialog.Builder(this).setTitle("Link type").setItems(arrayOf("Movie / video (save resume)","Live stream")){_,type->
                    val ch=Channel("direct_"+Identity.hash(url.trim()),"Direct video",url.trim(),kind=if(type==0)ContentKind.MOVIE else ContentKind.LIVE)
                    playItems(listOf(ch),0)
                }.show()
            }
            1->runCatching {openFile.launch(arrayOf("video/*","audio/*"))}.onFailure {toast("No file picker on this device. Use a laptop video link instead.")}
            2->startActivity(Intent(this,EditOnLaptopActivity::class.java))
            3->multiview()
            4->joinRoom()
            5->sortSection()
            6->load()
            7->playbackPreferences()
            8->AlertDialog.Builder(this).setTitle("Clear history for this source?").setMessage("This also clears its saved resume positions.")
                .setPositiveButton("Clear"){_,_->prefs.clearHistory();applyFilter()}.setNegativeButton("Cancel",null).show()
            9->checkUpdate()
            10->AlertDialog.Builder(this).setTitle("Red TV • Your own player").setMessage("Free local player. No account, ads or subscription.\n\nLong-press OK to organize channels. Use Tools → Edit from laptop to manage them on your home network.\n\nMultiview and paired TVs use additional source connections. Device codecs and source permissions determine what plays.").setPositiveButton("OK",null).show()
            11->browseSettings()
        }}.show()
    }
    private fun sortSection() {
        val target=section
        val modes=listOf("custom","az","za","number","category")
        AlertDialog.Builder(this).setTitle("Sort ${labels[sections.indexOf(target)]}")
            .setSingleChoiceItems(arrayOf("My order / provider order","Name A–Z","Name Z–A","Channel number","Category"),modes.indexOf(prefs.sectionSort(target))){d,i->
                prefs.setSectionSort(target,modes[i]);d.dismiss();rebuildCategories()
            }.setNeutralButton(if(prefs.usFirst(target))"US first: ON" else "US first: OFF"){_,_->
                prefs.setUsFirst(target,!prefs.usFirst(target));rebuildCategories();sortSection()
            }.setPositiveButton(if(prefs.favoritesFirst(target))"Favorites first: ON" else "Favorites first: OFF"){_,_->
                prefs.setFavoritesFirst(target,!prefs.favoritesFirst(target));rebuildCategories();sortSection()
            }.setNegativeButton("Done",null).show()
    }
    private fun browseSettings() {
        if(section !in sections.take(4)){toast("Select Live TV, Sports, Movies or Series first.");return}
        val target=section
        lifecycleScope.launch {
            val groups=withContext(Dispatchers.Default) {prefs.displayChannels(catalog.filter {it.section==target}).map {it.category}.distinct().sorted()}
            val countries=groups.map {BrowseGroups.country(it)}.filter {it.isNotBlank()}.distinct().sorted()
            val options=arrayOf("Hide countries","Hide individual groups","Show all groups")
            AlertDialog.Builder(this@MainActivity).setTitle("Browsing: ${labels[sections.indexOf(target)]}").setItems(options){_,choice->
                if(choice==2){prefs.showAllBrowseGroups(target);rebuildCategories();return@setItems}
                val values=if(choice==0)countries else groups
                val hidden=(if(choice==0)prefs.browseCountries(target) else prefs.browseGroups(target)).toMutableSet()
                AlertDialog.Builder(this@MainActivity).setTitle("Checked = hidden from browsing • RIGHT → Done")
                    .setMultiChoiceItems(values.toTypedArray(),values.map {it in hidden}.toBooleanArray()){_,i,checked->
                        if(checked)hidden.add(values[i]) else hidden.remove(values[i])
                        if(choice==0)prefs.setBrowseCountries(target,hidden) else prefs.setBrowseGroupHidden(target,values[i],checked)
                    }.setPositiveButton("Done"){_,_->rebuildCategories()}.setOnCancelListener {rebuildCategories()}.show().also {dialog->
                        dialog.listView.setOnKeyListener {_,key,event->
                            if(key==android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                                if(event.action==android.view.KeyEvent.ACTION_DOWN)dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
                                true
                            } else false
                        }
                    }
            }.show()
        }
    }
    private fun playbackPreferences() {
        stopPreview()
        val checked=booleanArrayOf(prefs.autoPlay,prefs.subtitleEnabled,prefs.hideDuplicates,prefs.channelPreview,prefs.sportsAlerts)
        AlertDialog.Builder(this).setTitle("Playback preferences").setMultiChoiceItems(arrayOf("Autoplay the next episode","Enable subtitles when available","Hide duplicate channel names","Muted channel preview when highlighted","Alert when a starred sports channel goes live"),checked){_,i,value->
            when(i){0->prefs.autoPlay=value;1->prefs.subtitleEnabled=value;2->prefs.hideDuplicates=value;3->prefs.channelPreview=value;4->prefs.sportsAlerts=value}
        }.setPositiveButton("Done"){_,_->applyFilter()}.show()
    }
    /** Multiview channels are picked right in the browser; the first one picked is the main view. */
    private fun multiview() {
        multiviewMenu()
    }
    private fun joinRoom() {
        val address=EditText(this).apply {hint="Host TV URL, e.g. http://192.168.1.20:8091";inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI}
        val code=EditText(this).apply {hint="Six-digit code";inputType=android.text.InputType.TYPE_CLASS_NUMBER}
        val box=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(32,8,32,8);addView(address);addView(code)}
        AlertDialog.Builder(this).setTitle("Join a TV on your home network")
            .setMessage("On the other TV, open player Options → Share to another TV. Pairing shares that video's source link with this TV. Live sync depends on the stream's timing information.")
            .setView(box).setPositiveButton("Join"){_,_->
                lifecycleScope.launch {
                    try {val url=address.text.toString().trim();val pin=code.text.toString().trim()
                        val token=withContext(Dispatchers.IO){RoomSyncClient(url).pair(pin)}
                        startActivity(Intent(this@MainActivity,PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_ROOM_URL,url).putExtra(PlayerActivity.EXTRA_ROOM_TOKEN,token))
                    }catch(e:CancellationException){throw e}catch(_:Exception){toast("Couldn't pair. Check the TV address, code and home network.")}
                }
            }.setNegativeButton("Cancel",null).show()
    }
    private fun sources() {
        val profiles=prefs.profiles()
        val names=profiles.map { (if(it.id==prefs.activeProfileId)"● " else "")+it.name } + "＋ Add source"
        AlertDialog.Builder(this).setTitle("Sources").setItems(names.toTypedArray()){_,which->
            if(which==profiles.size)startActivity(Intent(this,SetupActivity::class.java).putExtra(SetupActivity.EXTRA_NEW,true))
            else {
                val profile=profiles[which]
                AlertDialog.Builder(this).setTitle(profile.name).setItems(arrayOf("Use this source","Edit on TV","Delete source")){_,action->
                    when(action) {
                        0->{prefs.activeProfileId=profile.id;category=defaultCategory();load()}
                        1->{prefs.activeProfileId=profile.id;ContentRepository.dirty=true;startActivity(Intent(this,SetupActivity::class.java))}
                        2->AlertDialog.Builder(this).setTitle("Delete ${profile.name}?").setPositiveButton("Delete"){_,_->prefs.deleteProfile(profile.id);load()}.setNegativeButton("Cancel",null).show()
                    }
                }.show()
            }
        }.show()
    }
    private fun checkUpdate() {
        lifecycleScope.launch {
            try {
                val info=Updater.check()
                if(info==null){toast("No newer signed release is available.");return@launch}
                AlertDialog.Builder(this@MainActivity).setTitle("Update available").setMessage(info.label).setPositiveButton("Download"){_,_->
                    lifecycleScope.launch {try{Updater.downloadAndInstall(this@MainActivity,info.apkUrl)}catch(_:Exception){toast("Update could not be installed. Check connection and installation permission.")}}
                }.setNegativeButton("Later",null).show()
            }catch(_:Exception){toast("Couldn't check for updates. Try again later.")}
        }
    }
    private fun textInput(title:String,initial:String,save:(String)->Unit) {
        val input=EditText(this).apply {setText(initial);setSingleLine();selectAll()}
        AlertDialog.Builder(this).setTitle(title).setView(input).setPositiveButton("OK"){_,_->save(input.text.toString())}.setNegativeButton("Cancel",null).show()
    }
    private fun showEmpty(message:String){b.emptyState.text=message;b.emptyState.visibility=View.VISIBLE}
    private fun toast(message:String){Toast.makeText(this,message,Toast.LENGTH_LONG).show()}
    companion object { const val EXTRA_MULTI_WITH="multiWith" }
}
