package com.redtv.redskip;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Presses skip / next / still-watching buttons inside the target apps.
 * Scans are throttled and every scan is wrapped so one bad screen read can never stop the service.
 */
public class SkipService extends AccessibilityService {
    private static final String TAG = "RedSkip";
    private static final String LEARN_TAG = "RedSkipLearn";
    private static final int MAX_NODES = 500;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Long> lastClick = new HashMap<>();
    private final Set<String> learned = new HashSet<>();
    private long lastScan;
    private boolean pending;
    private String pendingPkg;

    @Override
    protected void onServiceConnected() {
        Prefs.initDefaults(this);
        Log.i(TAG, "service connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        try {
            if (event == null || event.getPackageName() == null) return;
            String pkg = event.getPackageName().toString();
            if (!Prefs.appOn(this, pkg)) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastScan < 400) {
                pendingPkg = pkg;
                if (!pending) {
                    pending = true;
                    handler.postDelayed(() -> { pending = false; scan(pendingPkg); }, 450);
                }
                return;
            }
            scan(pkg);
        } catch (Throwable t) {
            Log.w(TAG, "event skipped: " + t);
        }
    }

    private void scan(String eventPkg) {
        try {
            lastScan = SystemClock.uptimeMillis();
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            String pkg = root.getPackageName() != null ? root.getPackageName().toString() : eventPkg;
            if (pkg == null || !Prefs.appOn(this, pkg)) return;

            List<AccessibilityNodeInfo> nodes = collect(root);
            List<String> labels = new ArrayList<>(nodes.size());
            boolean stillPrompt = false;
            boolean learn = Prefs.on(this, Prefs.LEARN);
            for (AccessibilityNodeInfo n : nodes) {
                String label = label(n);
                labels.add(label);
                if (label == null) continue;
                if (learn && label.length() <= 60 && learned.add(pkg + "|" + label)) {
                    Log.i(LEARN_TAG, pkg + " | " + label + " | clickable=" + n.isClickable() + " | id=" + n.getViewIdResourceName());
                }
                for (String p : Targets.STILL_PROMPT) if (label.contains(p)) { stillPrompt = true; break; }
            }

            boolean intro = Prefs.on(this, Prefs.INTRO), recap = Prefs.on(this, Prefs.RECAP),
                    credits = Prefs.on(this, Prefs.CREDITS), still = Prefs.on(this, Prefs.STILL);
            for (int i = 0; i < nodes.size(); i++) {
                String label = labels.get(i);
                if (label == null) continue;
                AccessibilityNodeInfo n = nodes.get(i);
                if (!n.isVisibleToUser()) continue;
                boolean hit = (intro && matches(label, Targets.INTRO))
                        || (recap && matches(label, Targets.RECAP))
                        || (credits && matches(label, Targets.CREDITS))
                        || (still && stillPrompt && exact(label, Targets.STILL_BUTTON));
                if (hit && press(n, pkg, label)) return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "scan skipped: " + t);
        }
    }

    private static List<AccessibilityNodeInfo> collect(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty() && out.size() < MAX_NODES) {
            AccessibilityNodeInfo n = queue.poll();
            if (n == null) continue;
            out.add(n);
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo child = n.getChild(i);
                if (child != null) queue.add(child);
            }
        }
        return out;
    }

    /** Text or description, lowercased, punctuation stripped: "Skip Intro ›" -> "skip intro". */
    static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        if (t == null || t.length() == 0) return null;
        String s = t.toString().toLowerCase(Locale.US).replace('’', '\'');
        s = s.replaceAll("[^a-z0-9' ,]", " ").replaceAll("\\s+", " ").trim();
        return s.isEmpty() ? null : s;
    }

    /** "skip intro" matches "skip intro" and "skip intro 5", not a long sentence that mentions it. */
    static boolean matches(String label, String[] phrases) {
        for (String p : phrases) {
            if (label.equals(p)) return true;
            if (label.startsWith(p + " ") && label.length() <= p.length() + 14) return true;
        }
        return false;
    }

    static boolean exact(String label, String[] phrases) {
        for (String p : phrases) if (label.equals(p)) return true;
        return false;
    }

    private boolean press(AccessibilityNodeInfo node, String pkg, String label) {
        String key = pkg + "|" + label;
        long now = SystemClock.uptimeMillis();
        Long last = lastClick.get(key);
        if (last != null && now - last < 3000) return false;
        AccessibilityNodeInfo c = node;
        for (int depth = 0; depth < 4 && c != null; depth++) {
            if (c.isClickable() && c.isEnabled()) {
                if (c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    lastClick.put(key, now);
                    Prefs.addSkip(this);
                    Log.i(TAG, "pressed \"" + label + "\" in " + pkg);
                    return true;
                }
            }
            c = c.getParent();
        }
        return false;
    }

    @Override
    public void onInterrupt() {}
}
