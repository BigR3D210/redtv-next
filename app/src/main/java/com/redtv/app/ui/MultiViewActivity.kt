package com.redtv.app.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.redtv.app.data.ContentRepository
import com.redtv.app.data.Prefs
import com.redtv.app.model.Channel
import java.util.Collections

/**
 * Multiview. Pane frames sit at absolute positions inside [stage], so changing layout or promoting a
 * pane to the main view only moves views: the streams keep playing without restarting.
 *
 * Panes never change alpha: a translucent parent blanks a SurfaceView on Fire OS (Android 9 and older),
 * which made only the highlighted pane show video. Focus and audio are shown with borders instead.
 * Panes start staggered, cap their resolution, and only the audio pane decodes audio.
 */
@UnstableApi
class MultiViewActivity : AppCompatActivity() {
    private class Pane(val frame: FrameLayout) {
        var channel: Channel? = null
        var engine: PlaybackEngine? = null
        var label: TextView? = null
    }

    private lateinit var prefs: Prefs
    private lateinit var stage: FrameLayout
    private lateinit var help: Button
    private val store by lazy { getSharedPreferences("multiview", MODE_PRIVATE) }
    private val channels = mutableListOf<Channel>()
    private val panes = mutableListOf<Pane>()
    private val positions = mutableMapOf<String, Long>()
    private val starter = Handler(Looper.getMainLooper())
    private var layout = MultiviewLayout.MAIN
    private var active = 0
    private var queueKey: String? = null
    private var pickingFor = -1
    private var stageW = 0
    private var stageH = 0

    /** Channels from the browser section multiview was opened from, for "Add channel". */
    private val pool by lazy { intent.getStringExtra(EXTRA_POOL)?.let { ContentRepository.readQueue(this, it) }.orEmpty() }

    private val guidePick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = result.data?.getStringArrayListExtra(GuideActivity.EXTRA_PICKED)?.firstOrNull()
        val ch = id?.let { ContentRepository.channelById(it) }
        if (ch != null && pickingFor >= 0) setPaneChannel(pickingFor, ch)
        pickingFor = -1
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        ContentRepository.initialize(this)
        if (!ContentRepository.hasAny()) ContentRepository.restore(prefs)
        queueKey = savedInstanceState?.getString(PlayerActivity.EXTRA_QUEUE) ?: intent.getStringExtra(PlayerActivity.EXTRA_QUEUE)
        channels.addAll(queueKey?.let { ContentRepository.readQueue(this, it) }.orEmpty().filter { !it.isSeries && it.streamUrl.isNotBlank() }.take(MAX_PANES))
        if (channels.isEmpty()) channels.addAll(intent.getStringArrayListExtra(PlayerActivity.EXTRA_IDS).orEmpty().mapNotNull { ContentRepository.channelById(it) }.filter { !it.isSeries }.take(MAX_PANES))
        layout = MultiviewLayout.pick(MultiviewLayout.named(savedInstanceState?.getString("layout") ?: intent.getStringExtra(EXTRA_LAYOUT) ?: store.getString("layout", null)), channels.size)
        active = (savedInstanceState?.getInt("active") ?: 0).coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        pickingFor = savedInstanceState?.getInt("pickingFor", -1) ?: -1
        savedInstanceState?.getBundle("positions")?.let { bundle -> bundle.keySet().forEach { positions[it] = bundle.getLong(it) } }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(android.graphics.Color.BLACK) }
        help = Button(this).apply { isAllCaps = false; setOnClickListener { layoutOptions() } }
        root.addView(help, LinearLayout.LayoutParams(-1, -2))
        stage = FrameLayout(this)
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        stage.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            if (right - left != stageW || bottom - top != stageH) { stageW = right - left; stageH = bottom - top; stage.post { placePanes() } }
        }
        setContentView(root)
    }

    override fun onStart() { super.onStart(); render() }

    private fun rememberQueue() { queueKey = ContentRepository.createQueue(this, channels) }

    private fun releasePlayers() {
        starter.removeCallbacksAndMessages(null)
        panes.forEach { p -> p.engine?.let { e -> p.channel?.let { positions[it.id] = e.player.currentPosition }; e.release() }; p.engine = null }
    }

    /** Builds every pane from scratch. Used on open and on return from full screen or the guide. */
    private fun render() {
        releasePlayers()
        stage.removeAllViews()
        panes.clear()
        repeat(layout.slots) { slot ->
            val pane = newPane()
            val ch = channels.getOrNull(slot)
            if (ch == null) showPlaceholder(pane) else startPane(pane, ch, slot * STAGGER_MS)
        }
        updateHelp(); placePanes(); refreshPanes()
        panes.getOrNull(active)?.frame?.requestFocus()
        rememberQueue()
    }

    private fun newPane(): Pane {
        val pane = Pane(FrameLayout(this))
        pane.frame.apply {
            isFocusable = true
            isClickable = true
            setPadding(BORDER, BORDER, BORDER, BORDER)
            // Border only. Never touch alpha here (see class comment).
            setOnFocusChangeListener { v, focused -> v.background = border(panes.indexOf(pane), focused) }
            setOnClickListener { onPaneClicked(panes.indexOf(pane)) }
        }
        panes.add(pane)
        stage.addView(pane.frame, FrameLayout.LayoutParams(0, 0))
        return pane
    }

    private fun showPlaceholder(pane: Pane) {
        pane.frame.removeAllViews()
        pane.channel = null; pane.label = null
        pane.frame.addView(TextView(this).apply { text = "+ Add channel"; setTextColor(-1); gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun startPane(pane: Pane, ch: Channel, delayMs: Long) {
        pane.frame.removeAllViews()
        pane.channel = ch
        val view = PlayerView(this).apply { useController = false; isFocusable = false; resizeMode = prefs.resizeMode }
        pane.frame.addView(view, FrameLayout.LayoutParams(-1, -1))
        val label = TextView(this).apply {
            setTextColor(-1); setBackgroundColor(0xAA000000.toInt()); setPadding(12, 6, 12, 6)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        pane.frame.addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        pane.label = label
        val engine = PlaybackEngine(this, prefs, { status -> showStatus(pane, status) }, compactBuffer = true)
        pane.engine = engine
        view.player = engine.player
        configure(pane)
        val start = positions[ch.id] ?: if (ch.isVod) prefs.resumePosition(ch.id) else 0L
        if (delayMs <= 0) { showStatus(pane, null); engine.play(ch, start) }
        else {
            // Stagger starts so decoders and provider connections are not all opened at once.
            showStatus(pane, "Starting…")
            starter.postDelayed({ if (pane.engine === engine) engine.play(ch, start) }, delayMs)
        }
    }

    private fun showStatus(pane: Pane, status: String?) {
        val ch = pane.channel ?: return
        pane.label?.text = prefs.displayChannel(ch).name + if (status != null) " • $status" else ""
    }

    private fun placePanes() {
        val w = stage.width
        val h = stage.height
        if (w == 0 || h == 0) return
        layout.rects(w, h).forEachIndexed { i, r ->
            val frame = panes.getOrNull(i)?.frame ?: return@forEachIndexed
            frame.layoutParams = FrameLayout.LayoutParams(r[2] - r[0] - 2 * GAP, r[3] - r[1] - 2 * GAP).apply {
                leftMargin = r[0] + GAP; topMargin = r[1] + GAP
            }
        }
    }

    /** Audio only for the active pane; the main view gets full quality, small views get less. */
    private fun configure(pane: Pane) {
        val i = panes.indexOf(pane)
        val engine = pane.engine ?: return
        engine.setAudioEnabled(i == active)
        when {
            layout == MultiviewLayout.MAIN && i == 0 -> engine.limitVideoSize(1920, 1080)
            layout == MultiviewLayout.MAIN -> engine.limitVideoSize(640, 360)
            layout == MultiviewLayout.GRID4 -> engine.limitVideoSize(960, 540)
            else -> engine.limitVideoSize(1280, 720)
        }
    }

    private fun refreshPanes() { panes.forEachIndexed { i, p -> configure(p); p.frame.background = border(i, p.frame.hasFocus()) } }

    /** White = highlighted, red = the pane you hear, grey = others. */
    private fun border(i: Int, focused: Boolean) = GradientDrawable().apply {
        setColor(0xFF000000.toInt())
        setStroke(BORDER, when { focused -> 0xFFFFFFFF.toInt(); i == active -> 0xFFE53935.toInt(); else -> 0xFF333333.toInt() })
    }

    private fun updateHelp() {
        help.text = layout.title + " • " +
            (if (layout == MultiviewLayout.MAIN) "OK on a small view makes it main • OK on main for options" else "OK on a view for audio and options") +
            " • Menu: layout / save preset"
    }

    private fun onPaneClicked(i: Int) {
        if (i < 0) return
        if (i >= channels.size) { pickChannel(i); return }
        if (layout == MultiviewLayout.MAIN && i > 0) { promote(i); return }
        setAudio(i); paneOptions(i)
    }

    /** Swaps a small view into the main slot. Both streams keep playing; only their positions change. */
    private fun promote(i: Int) {
        if (i <= 0 || i >= channels.size) return
        Collections.swap(panes, 0, i); Collections.swap(channels, 0, i)
        active = 0
        placePanes(); refreshPanes()
        panes[0].frame.requestFocus()
        rememberQueue()
    }

    private fun makeMain(i: Int) {
        if (layout != MultiviewLayout.MAIN) switchLayout(MultiviewLayout.MAIN)
        if (i == 0) setAudio(0) else promote(i)
    }

    private fun setAudio(i: Int) { active = i; refreshPanes() }

    private fun item(label: String, action: () -> Unit) = label to action

    private fun paneOptions(i: Int) {
        val actions = mutableListOf(item("Listen to this view") { setAudio(i) })
        if (layout != MultiviewLayout.MAIN || i > 0) actions += item("Make this the main view") { makeMain(i) }
        actions += item("Full screen") { fullScreen(i) }
        actions += item("Replace channel") { pickChannel(i) }
        actions += item("Remove view") { removePane(i) }
        actions += item("Retry") { panes.getOrNull(i)?.engine?.retryManually() }
        actions += item("Change layout") { layoutOptions() }
        AlertDialog.Builder(this).setTitle(prefs.displayChannel(channels[i]).name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, n -> actions[n].second() }.show()
    }

    private fun fullScreen(i: Int) {
        val ch = channels.getOrNull(i) ?: return
        panes.getOrNull(i)?.engine?.save()
        val key = ContentRepository.createQueue(this, listOf(ch))
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_QUEUE, key))
    }

    private fun removePane(i: Int) {
        if (i >= channels.size) return
        val pane = panes[i]
        pane.engine?.let { e -> positions[channels[i].id] = e.player.currentPosition; e.release() }
        pane.engine = null
        stage.removeView(pane.frame)
        panes.removeAt(i); channels.removeAt(i)
        showPlaceholder(newPane())
        active = when { active == i -> 0; active > i -> active - 1; else -> active }.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        placePanes(); refreshPanes(); rememberQueue()
        panes.getOrNull(active)?.frame?.requestFocus()
    }

    /** Replaces a running view in place, or fills the first empty view. Other views keep playing. */
    private fun setPaneChannel(index: Int, ch: Channel) {
        if (index < channels.size) {
            val pane = panes.getOrNull(index) ?: return
            val engine = pane.engine
            engine?.let { e -> pane.channel?.let { positions[it.id] = e.player.currentPosition } }
            channels[index] = ch
            if (engine == null) startPane(pane, ch, 0L)
            else { pane.channel = ch; showStatus(pane, null); engine.play(ch, positions[ch.id] ?: if (ch.isVod) prefs.resumePosition(ch.id) else 0L) }
        } else {
            if (channels.size >= layout.slots) return
            channels.add(ch)
            panes.getOrNull(channels.size - 1)?.let { startPane(it, ch, 0L) }
        }
        refreshPanes(); rememberQueue()
    }

    private fun pickChannel(index: Int) {
        val title = intent.getStringExtra(EXTRA_POOL_TITLE)?.takeIf { it.isNotBlank() } ?: "the section you came from"
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (pool.isNotEmpty()) actions += item("From $title") { pickFromList(index, pool, title) }
        actions += item("Search by name") { searchChannel(index) }
        actions += item("Pick from TV guide") {
            pickingFor = index
            guidePick.launch(Intent(this, GuideActivity::class.java).putExtra(GuideActivity.EXTRA_PICK_MAX, 1))
        }
        AlertDialog.Builder(this).setTitle(if (index < channels.size) "Replace channel" else "Add channel")
            .setItems(actions.map { it.first }.toTypedArray()) { _, n -> actions[n].second() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pickFromList(index: Int, list: List<Channel>, title: String) {
        val options = list.filter { c -> channels.none { it.id == c.id } }
        AlertDialog.Builder(this).setTitle(title).setItems(options.map { prefs.displayChannel(it).name }.toTypedArray()) { _, n ->
            setPaneChannel(index, options[n])
        }.setNegativeButton("Cancel", null).show()
    }

    private fun searchChannel(index: Int) {
        val choices = ContentRepository.allChannels().filter { !it.isSeries && it.streamUrl.isNotBlank() && !prefs.isHidden(it.id) }.sortedBy { it.name.lowercase() }
        val input = EditText(this).apply { hint = "Search channels"; isSingleLine = true }
        AlertDialog.Builder(this).setTitle("Find a channel").setView(input).setPositiveButton("Search") { _, _ ->
            val matches = choices.filter { it.name.contains(input.text.toString(), true) }.take(200)
            AlertDialog.Builder(this).setTitle("Choose a channel").setItems(matches.map { prefs.displayChannel(it).name }.toTypedArray()) { _, chosen ->
                setPaneChannel(index, matches[chosen])
            }.setNegativeButton("Cancel", null).show()
        }.setNegativeButton("Cancel", null).show()
    }

    /** Changes layout without restarting views that still fit. Views beyond the new layout's size stop. */
    private fun switchLayout(next: MultiviewLayout) {
        if (next == layout) return
        layout = next
        store.edit().putString("layout", next.name).apply()
        while (panes.size > next.slots) {
            val p = panes.removeAt(panes.lastIndex)
            p.engine?.let { e -> p.channel?.let { positions[it.id] = e.player.currentPosition }; e.release() }
            p.engine = null
            stage.removeView(p.frame)
        }
        while (channels.size > next.slots) channels.removeAt(channels.lastIndex)
        while (panes.size < next.slots) showPlaceholder(newPane())
        active = active.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        updateHelp(); placePanes(); refreshPanes(); rememberQueue()
        panes.getOrNull(active)?.frame?.requestFocus()
    }

    private fun layoutOptions() {
        val all = MultiviewLayout.values()
        val labels = all.map { (if (it == layout) "✓ " else "") + it.title + if (channels.size > it.slots) " (keeps first ${it.slots})" else "" }
        AlertDialog.Builder(this).setTitle("Multiview layout")
            .setItems(labels.toTypedArray()) { _, n -> switchLayout(all[n]) }
            .setNeutralButton("Save as preset") { _, _ -> savePreset() }
            .setNegativeButton("Close", null).show()
    }

    /** Saves these channels + this layout so Tools > Multiview can reopen them in one click. */
    private fun savePreset() {
        if (channels.size < 2) { android.widget.Toast.makeText(this, "Add at least two channels first.", android.widget.Toast.LENGTH_SHORT).show(); return }
        val input = EditText(this).apply { hint = "Preset name, e.g. NFL Sunday"; isSingleLine = true }
        AlertDialog.Builder(this).setTitle("Save multiview preset").setView(input).setPositiveButton("Save") { _, _ ->
            val name = input.text.toString().trim().ifBlank { channels.joinToString(" + ") { prefs.displayChannel(it).name }.take(40) }
            MultiviewPresets.save(this, MultiviewPresets.Preset(name, channels.map { it.id }, layout.name))
            android.widget.Toast.makeText(this, "Saved \"$name\". Open it from Tools > Multiview.", android.widget.Toast.LENGTH_LONG).show()
        }.setNegativeButton("Cancel", null).show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) { layoutOptions(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        panes.forEach { p -> p.engine?.let { e -> p.channel?.let { positions[it.id] = e.player.currentPosition }; e.save() } }
        rememberQueue()
        outState.putString(PlayerActivity.EXTRA_QUEUE, queueKey)
        outState.putString("layout", layout.name)
        outState.putInt("active", active)
        outState.putInt("pickingFor", pickingFor)
        outState.putBundle("positions", Bundle().apply { positions.forEach { (id, pos) -> putLong(id, pos) } })
        super.onSaveInstanceState(outState)
    }

    override fun onStop() { releasePlayers(); super.onStop() }

    companion object {
        const val EXTRA_PANES = "panes"
        const val EXTRA_POOL = "pool"
        const val EXTRA_POOL_TITLE = "poolTitle"
        const val EXTRA_LAYOUT = "layout"
        private const val MAX_PANES = 4
        private const val STAGGER_MS = 800L
        private const val BORDER = 6
        private const val GAP = 3
    }
}
