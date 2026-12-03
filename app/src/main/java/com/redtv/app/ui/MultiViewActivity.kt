package com.redtv.app.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.redtv.app.data.ContentRepository
import com.redtv.app.data.Prefs
import com.redtv.app.model.Channel

/**
 * Each pane owns its decoder. Panes never change alpha: a translucent parent blanks a SurfaceView on
 * Fire OS (Android 9 and older), which made only the highlighted pane show video.
 * Panes start staggered, cap their resolution, and only the audio pane decodes audio.
 */
@UnstableApi
class MultiViewActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private lateinit var root: LinearLayout
    private val channels = mutableListOf<Channel>()
    private val engines = mutableListOf<PlaybackEngine>()
    private val labels = mutableListOf<TextView>()
    private val frames = mutableListOf<FrameLayout>()
    private val starter = Handler(Looper.getMainLooper())
    private val positions = mutableMapOf<String, Long>()
    private var active = 0
    private var capacity = 2
    private var queueKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        ContentRepository.initialize(this)
        ContentRepository.restore(prefs)
        queueKey = savedInstanceState?.getString(PlayerActivity.EXTRA_QUEUE) ?: intent.getStringExtra(PlayerActivity.EXTRA_QUEUE)
        channels.addAll(queueKey?.let { ContentRepository.readQueue(this, it) }.orEmpty().filter { !it.isSeries && it.streamUrl.isNotBlank() }.take(4))
        if (channels.isEmpty()) channels.addAll(intent.getStringArrayListExtra(PlayerActivity.EXTRA_IDS).orEmpty().mapNotNull { ContentRepository.channelById(it) }.filter { !it.isSeries }.take(4))
        capacity = if ((savedInstanceState?.getInt("capacity") ?: intent.getIntExtra(EXTRA_PANES, channels.size)) > 2) 4 else 2
        while (channels.size > capacity) channels.removeAt(channels.lastIndex)
        active = (savedInstanceState?.getInt("active") ?: 0).coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        savedInstanceState?.getBundle("positions")?.let { bundle -> bundle.keySet().forEach { positions[it] = bundle.getLong(it) } }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(android.graphics.Color.BLACK) }
        setContentView(root)
    }

    override fun onStart() { super.onStart(); render() }

    private fun rememberQueue() { queueKey = ContentRepository.createQueue(this, channels) }

    private fun releasePlayers() {
        starter.removeCallbacksAndMessages(null)
        labels.clear(); frames.clear()
        engines.forEach { engine -> engine.channel?.let { positions[it.id] = engine.player.currentPosition }; engine.release() }
        engines.clear()
    }

    private fun render() {
        releasePlayers()
        root.removeAllViews()
        val help = Button(this).apply {
            text = "${capacity} views • OK on a pane for audio and options • Menu changes layout"
            setOnClickListener { layoutOptions() }
        }
        root.addView(help, LinearLayout.LayoutParams(-1, -2))
        val rows = if (capacity == 4) 2 else 1
        repeat(rows) { rowIndex ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            root.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
            repeat(2) { col ->
                val i = rowIndex * 2 + col
                val frame = FrameLayout(this).apply {
                    isFocusable = true
                    isClickable = true
                    setPadding(6, 6, 6, 6)
                    background = paneBorder(i, false)
                    // Border only. Never touch alpha here (see class comment).
                    setOnFocusChangeListener { v, focused -> v.background = paneBorder(i, focused) }
                    setOnClickListener { if (i < channels.size) { setAudio(i); paneOptions(i) } else pickChannel(i) }
                }
                frames.add(frame)
                row.addView(frame, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(3, 3, 3, 3) })
                val ch = channels.getOrNull(i)
                if (ch == null) {
                    frame.addView(TextView(this).apply { text = "+ Add channel"; setTextColor(-1); gravity = android.view.Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
                } else {
                    val view = PlayerView(this).apply { useController = false; isFocusable = false; resizeMode = prefs.resizeMode }
                    frame.addView(view, FrameLayout.LayoutParams(-1, -1))
                    val label = TextView(this).apply { text = prefs.displayChannel(ch).name; setTextColor(-1); setBackgroundColor(0xAA000000.toInt()); setPadding(12, 8, 12, 8) }
                    frame.addView(label, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
                    labels.add(label)
                    val pane = engines.size
                    val engine = PlaybackEngine(this, prefs, { status ->
                        val current = channels.getOrNull(pane) ?: ch
                        label.text = prefs.displayChannel(current).name + if (status != null) " • $status" else ""
                    }, compactBuffer = true)
                    if (capacity == 4) engine.limitVideoSize(960, 540) else engine.limitVideoSize(1280, 720)
                    engine.setAudioEnabled(i == active)
                    view.player = engine.player
                    engines.add(engine)
                    val start = positions[ch.id] ?: if (ch.isVod) prefs.resumePosition(ch.id) else 0L
                    // Stagger starts so decoders and provider connections are not all opened at once.
                    if (pane == 0) engine.play(ch, start)
                    else { label.text = prefs.displayChannel(ch).name + " • Starting…"; starter.postDelayed({ engine.play(ch, start) }, pane * STAGGER_MS) }
                }
                if (i == active) frame.requestFocus()
            }
        }
        rememberQueue()
    }

    private fun setAudio(i: Int) {
        active = i
        engines.forEachIndexed { n, e -> e.setAudioEnabled(n == i) }
        frames.forEachIndexed { n, f -> f.background = paneBorder(n, f.hasFocus()) }
    }

    /** White = highlighted, red = the pane you hear, grey = others. */
    private fun paneBorder(i: Int, focused: Boolean) = GradientDrawable().apply {
        setColor(0xFF000000.toInt())
        setStroke(6, when { focused -> 0xFFFFFFFF.toInt(); i == active -> 0xFFE53935.toInt(); else -> 0xFF333333.toInt() })
    }

    /** Swaps one pane in place so the other panes keep playing. */
    private fun replacePane(index: Int, ch: Channel) {
        val engine = engines.getOrNull(index)
        if (index >= channels.size || engine == null) { if (index < channels.size) channels[index] = ch else channels.add(ch); render(); return }
        engine.channel?.let { positions[it.id] = engine.player.currentPosition }
        channels[index] = ch
        labels.getOrNull(index)?.text = prefs.displayChannel(ch).name
        engine.play(ch, positions[ch.id] ?: if (ch.isVod) prefs.resumePosition(ch.id) else 0L)
        rememberQueue()
    }

    private fun paneOptions(i: Int) {
        AlertDialog.Builder(this).setTitle(channels[i].name).setItems(arrayOf("Listen to this pane", "Full screen", "Replace channel", "Remove pane", "Retry")) { _, option ->
            when (option) {
                0 -> setAudio(i)
                1 -> {
                    engines.getOrNull(i)?.save()
                    val key = ContentRepository.createQueue(this, listOf(channels[i]))
                    startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE, key))
                }
                2 -> pickChannel(i)
                3 -> { channels.removeAt(i); active = active.coerceAtMost((channels.size - 1).coerceAtLeast(0)); render() }
                4 -> engines.getOrNull(i)?.retryManually()
            }
        }.show()
    }

    private fun pickChannel(index: Int) {
        val choices = ContentRepository.allChannels().filter { !it.isSeries && it.streamUrl.isNotBlank() && !prefs.isHidden(it.id) }.sortedBy { it.name.lowercase() }
        val input = android.widget.EditText(this).apply { hint = "Search channels"; isSingleLine = true }
        AlertDialog.Builder(this).setTitle("Find a channel").setView(input).setPositiveButton("Search") { _, _ ->
            val matches = choices.filter { it.name.contains(input.text.toString(), true) }.take(200)
            AlertDialog.Builder(this).setTitle("Choose a channel").setItems(matches.map { prefs.displayChannel(it).name }.toTypedArray()) { _, chosen ->
                replacePane(index, matches[chosen])
            }.setNegativeButton("Cancel", null).show()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun layoutOptions() {
        AlertDialog.Builder(this).setTitle("Multiview").setMessage("More panes need more hardware decoders and provider connections. If a pane cannot play, use two views or full screen.")
            .setPositiveButton(if (capacity == 2) "Use four views" else "Use two views") { _, _ ->
                capacity = if (capacity == 2) 4 else 2
                while (channels.size > capacity) channels.removeAt(channels.lastIndex)
                active = active.coerceAtMost((channels.size - 1).coerceAtLeast(0)); render()
            }.setNegativeButton("Close", null).show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) { layoutOptions(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        engines.forEach { engine -> engine.channel?.let { positions[it.id] = engine.player.currentPosition }; engine.save() }
        rememberQueue()
        outState.putString(PlayerActivity.EXTRA_QUEUE, queueKey)
        outState.putInt("capacity", capacity); outState.putInt("active", active)
        outState.putBundle("positions", Bundle().apply { positions.forEach { (id, pos) -> putLong(id, pos) } })
        super.onSaveInstanceState(outState)
    }
    override fun onStop() { releasePlayers(); super.onStop() }
    companion object {
        const val EXTRA_PANES = "panes"
        private const val STAGGER_MS = 800L
    }
}
