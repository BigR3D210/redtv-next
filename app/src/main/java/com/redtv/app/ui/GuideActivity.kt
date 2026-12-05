package com.redtv.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.ui.PlayerView
import com.redtv.app.R
import com.redtv.app.data.ContentRepository
import com.redtv.app.data.Prefs
import com.redtv.app.model.Channel
import com.redtv.app.model.ContentKind
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class GuideActivity:AppCompatActivity() {
    private lateinit var prefs:Prefs
    private lateinit var rows:RecyclerView
    private lateinit var heading:TextView
    private lateinit var times:LinearLayout
    private var channels=emptyList<Channel>()
    private var start=0L
    private var favoritesOnly=false
    /** Pick mode: 0 = normal guide, 1 = choose one channel (returns it), 2+ = choose channels for multiview. */
    private var pickMax=0
    private val picked=linkedSetOf<String>()
    private var pickButton:Button?=null
    /** Muted preview of the highlighted channel (uses the same Playback preferences switch as the browser). */
    private lateinit var previewBox:FrameLayout
    private lateinit var previewView:PlayerView
    private lateinit var previewLabel:TextView
    private var previewEngine:PlaybackEngine?=null
    private var previewJob:Job?=null
    private var previewId:String?=null
    private val span=3*60*60*1000L
    private val format=SimpleDateFormat("EEE h:mm a",Locale.getDefault())
    private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
    override fun onCreate(state:Bundle?) {
        super.onCreate(state);prefs=Prefs(this);ContentRepository.initialize(this)
        pickMax=intent.getIntExtra(EXTRA_PICK_MAX,0)
        picked.addAll(state?.getStringArrayList(EXTRA_PICKED) ?: intent.getStringArrayListExtra(EXTRA_PICKED).orEmpty())
        start=state?.getLong("start") ?: (System.currentTimeMillis()/1800000)*1800000
        val root=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(24),dp(12),dp(24),dp(12));setBackgroundResource(R.color.bg)}
        heading=TextView(this).apply {textSize=22f;setTextColor(getColor(R.color.text_primary))};root.addView(heading)
        val controls=LinearLayout(this)
        fun button(label:String,action:()->Unit){controls.addView(Button(this).apply {text=label;setOnClickListener{action()}})}
        if(pickMax>1)controls.addView(Button(this).apply {pickButton=this;isAllCaps=false;setOnClickListener{finishPick()}})
        button("Back"){finish()};button("Earlier"){start-=span;render()};button("Now"){start=(System.currentTimeMillis()/1800000)*1800000;render()}
        button("Later"){start+=span;render()};button("Favorites / All"){favoritesOnly=!favoritesOnly;render()}
        button("Refresh"){lifecycleScope.launch {try{ContentRepository.refreshEpg(prefs);render()}catch(_:Exception){Toast.makeText(this@GuideActivity,"Guide refresh unavailable.",Toast.LENGTH_LONG).show()}}}
        root.addView(controls)
        times=LinearLayout(this);root.addView(times)
        rows=RecyclerView(this).apply {layoutManager=LinearLayoutManager(this@GuideActivity)}
        root.addView(rows,LinearLayout.LayoutParams(-1,0,1f))
        val frame=FrameLayout(this);frame.addView(root,FrameLayout.LayoutParams(-1,-1))
        previewBox=FrameLayout(this).apply {visibility=android.view.View.GONE;setBackgroundColor(android.graphics.Color.BLACK);setPadding(dp(2),dp(2),dp(2),dp(2))}
        previewView=PlayerView(this).apply {useController=false;isFocusable=false}
        previewBox.addView(previewView,FrameLayout.LayoutParams(-1,-1))
        previewLabel=TextView(this).apply {setTextColor(-1);textSize=12f;setBackgroundColor(0xAA000000.toInt());setPadding(dp(6),dp(3),dp(6),dp(3));maxLines=2}
        previewBox.addView(previewLabel,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
        frame.addView(previewBox,FrameLayout.LayoutParams(dp(300),dp(169),Gravity.TOP or Gravity.END).apply {setMargins(0,dp(10),dp(18),0)})
        setContentView(frame)
        lifecycleScope.launch {
            withContext(Dispatchers.IO){if(!ContentRepository.hasAny())ContentRepository.restore(prefs)}
            channels=prefs.orderedChannels(ContentRepository.allChannels()).filter {it.kind==ContentKind.LIVE && !prefs.isHidden(it.id)}
            render()
        }
    }
    override fun onSaveInstanceState(out:Bundle){out.putLong("start",start);out.putStringArrayList(EXTRA_PICKED,ArrayList(picked));super.onSaveInstanceState(out)}
    private fun render() {
        updateHeading()
        times.removeAllViews();times.addView(TextView(this).apply {text=if(favoritesOnly)"Favorites" else "Channels"},LinearLayout.LayoutParams(dp(175),dp(32)))
        repeat(6){i->times.addView(TextView(this).apply {text=SimpleDateFormat("h:mm a",Locale.getDefault()).format(Date(start+i*1800000));textSize=13f},LinearLayout.LayoutParams(0,dp(32),1f))}
        val items=channels.filter {!favoritesOnly || prefs.isFavorite(it.id)}
        rows.adapter=object:RecyclerView.Adapter<Row>() {
            override fun getItemCount()=items.size
            override fun onCreateViewHolder(parent:ViewGroup,viewType:Int)=Row(LinearLayout(parent.context).apply {orientation=LinearLayout.HORIZONTAL})
            override fun onBindViewHolder(holder:Row,position:Int) {
                val ch=items[position];holder.box.removeAllViews()
                val name=Button(this@GuideActivity).apply {text=ch.name;textSize=14f;isAllCaps=false;if(pickMax>0)mark(this,ch);setOnClickListener{if(pickMax>0)toggle(ch,this) else watch(ch)}}
                name.setOnFocusChangeListener {_,focused->if(focused)preview(ch)}
                holder.box.addView(name,LinearLayout.LayoutParams(dp(175),dp(76)))
                val track=LinearLayout(this@GuideActivity);holder.box.addView(track,LinearLayout.LayoutParams(0,dp(76),1f))
                val slots=GuideTimeline.slots(ContentRepository.epg[ch.epgChannelId].orEmpty(),start,start+span)
                slots.forEach {slot->
                    val p=slot.program
                    track.addView(Button(this@GuideActivity).apply {
                        text=p?.title ?: "No guide";textSize=13f;isAllCaps=false;maxLines=2
                        minWidth=0;minimumWidth=0;setPadding(dp(4),0,dp(4),0)
                        setBackgroundResource(R.drawable.bg_card)
                        if(p!=null && System.currentTimeMillis() in p.startMillis until p.stopMillis)setTextColor(getColor(R.color.accent))
                        setOnFocusChangeListener {_,focused->if(focused)preview(ch)}
                        setOnClickListener {
                            if(pickMax>0)toggle(ch,name) else if(p==null)watch(ch) else AlertDialog.Builder(this@GuideActivity).setTitle(p.title)
                                .setMessage("${ch.name}\n${format.format(Date(p.startMillis))}\n\n${p.description.orEmpty()}")
                                .setPositiveButton("Watch channel live"){_,_->watch(ch)}.setNegativeButton("Back",null).show()
                        }
                    },LinearLayout.LayoutParams(0,dp(72),(slot.end-slot.start).toFloat()/span))
                }
            }
        }
        if(items.isEmpty())heading.text="TV guide • No ${if(favoritesOnly)"favorite " else ""}live channels available"
    }
    private fun watch(ch:Channel){lifecycleScope.launch {
        val key=withContext(Dispatchers.IO){ContentRepository.createQueue(this@GuideActivity,channels)}
        startActivity(Intent(this@GuideActivity,PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE,key).putExtra(PlayerActivity.EXTRA_INDEX,channels.indexOfFirst{it.id==ch.id}))
    }}
    private fun preview(ch:Channel) {
        if(!prefs.channelPreview || ch.streamUrl.isBlank())return
        if(previewId==ch.id && (previewEngine!=null || previewJob?.isActive==true))return
        stopPreview();previewId=ch.id
        previewJob=lifecycleScope.launch {
            delay(800)
            val title=listOfNotNull(prefs.displayChannel(ch).name,ContentRepository.nowAndNext(ch.epgChannelId).first?.title).joinToString(" • ")
            previewLabel.text=title;previewBox.visibility=android.view.View.VISIBLE
            val engine=PlaybackEngine(this@GuideActivity,prefs,{message->previewLabel.text=if(message==null)title else "$title\n$message"},recordHistory=false,compactBuffer=true)
            engine.setAudioEnabled(false);engine.limitVideoSize(640,360)
            previewEngine=engine;previewView.player=engine.player;engine.play(ch)
        }
    }
    private fun stopPreview() {
        previewId=null;previewJob?.cancel();previewJob=null
        if(::previewView.isInitialized)previewView.player=null
        previewEngine?.release();previewEngine=null
        if(::previewBox.isInitialized)previewBox.visibility=android.view.View.GONE
    }
    override fun onPause(){stopPreview();super.onPause()}
    private fun updateHeading() {
        val window="${format.format(Date(start))}–${SimpleDateFormat("h:mm a",Locale.getDefault()).format(Date(start+span))}"
        heading.text=when {
            pickMax==1 -> "Choose a channel for this view • $window"
            pickMax>1 -> "Multiview • select up to $pickMax (${picked.size} selected) • press MENU to watch • $window"
            else -> "TV guide • $window"
        }
        pickButton?.text="Watch multiview (${picked.size})"
    }
    private fun mark(button:Button,ch:Channel) {
        val on=ch.id in picked
        button.text=(if(on)"✓ " else "")+ch.name
        button.setTextColor(getColor(if(on)R.color.accent else R.color.text_primary))
    }
    private fun toggle(ch:Channel,button:Button) {
        if(ch.id in picked)picked.remove(ch.id)
        else if(picked.size<pickMax)picked.add(ch.id)
        else {Toast.makeText(this,"Up to $pickMax channels. Unselect one first.",Toast.LENGTH_SHORT).show();return}
        if(pickMax==1){finishPick();return}
        mark(button,ch);updateHeading()
        if(picked.size==pickMax)Toast.makeText(this,"$pickMax selected. Press MENU to watch.",Toast.LENGTH_LONG).show()
    }
    /** Single pick returns the channel. Multi pick opens multiview; the first channel picked is the main view. */
    private fun finishPick() {
        if(pickMax>1 && intent.getBooleanExtra(EXTRA_PICK_WATCH,false)) {
            val chosen=picked.mapNotNull{ContentRepository.channelById(it)}
            if(chosen.size<2){Toast.makeText(this,"Select at least two channels.",Toast.LENGTH_SHORT).show();return}
            lifecycleScope.launch {
                val key=withContext(Dispatchers.IO){ContentRepository.createQueue(this@GuideActivity,chosen)}
                startActivity(Intent(this@GuideActivity,MultiViewActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE,key).putExtra(MultiViewActivity.EXTRA_PANES,chosen.size))
                finish()
            }
        } else {
            if(picked.isEmpty()){Toast.makeText(this,"Select a channel.",Toast.LENGTH_SHORT).show();return}
            setResult(RESULT_OK,Intent().putStringArrayListExtra(EXTRA_PICKED,ArrayList(picked)));finish()
        }
    }
    override fun onKeyDown(keyCode:Int,event:KeyEvent?):Boolean {
        if(pickMax>1 && (keyCode==KeyEvent.KEYCODE_MENU || keyCode==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)){finishPick();return true}
        return super.onKeyDown(keyCode,event)
    }
    private class Row(val box:LinearLayout):RecyclerView.ViewHolder(box)
    companion object {
        const val EXTRA_PICK_MAX="pickMax"
        const val EXTRA_PICKED="picked"
        const val EXTRA_PICK_WATCH="pickWatch"
    }
}

