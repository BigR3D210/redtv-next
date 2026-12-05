package com.redtv.redskip;

/** The apps RedSkip works in and the button text it presses. Tuned with Learn mode. */
final class Targets {
    private Targets() {}

    static final String CRUNCHYROLL = "com.crunchyroll.crunchyroid";
    static final String CRUNCHYSKIP = "com.minired.crunchyskip";

    static final String[][] APPS = {
            {"com.netflix.ninja", "Netflix"},
            {"com.hulu.livingroomplus", "Hulu"},
            {"com.wbd.stream", "Max"},
            {"com.disney.disneyplus", "Disney+"},
            {"com.amazon.amazonvideo.livingroom", "Prime Video"},
            {"com.apple.atve.androidtv.appletv", "Apple TV"},
            {CRUNCHYROLL, "Crunchyroll"},
    };

    /** Crunchyroll ships under two package names; both share one switch. */
    static String appKey(String pkg) {
        return "com.crunchyroll.tv".equals(pkg) ? CRUNCHYROLL : pkg;
    }

    static final String[] INTRO = {"skip intro", "skip opening", "skip intro and recap", "skip theme song", "skip title sequence"};
    static final String[] RECAP = {"skip recap", "skip previously", "skip summary"};
    static final String[] CREDITS = {"skip credits", "skip ending", "skip outro", "skip preview",
            "next episode", "play next episode", "watch next episode", "next ep", "play next"};
    /** Only pressed while a "still watching?" question is on screen. */
    static final String[] STILL_PROMPT = {"still watching", "are you still", "still there"};
    static final String[] STILL_BUTTON = {"continue watching", "keep watching", "i'm still watching", "im still watching",
            "still watching", "yes, keep watching", "continue playing", "continue", "yes", "i'm here", "im here"};
}
