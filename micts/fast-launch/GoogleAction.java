package dev.padhelper.fastcts;

import android.content.Context;
import android.content.Intent;

/**
 * Google functions a trigger can open besides Circle to Search (user request: chosen inside 앱 선택). Stored in the same
 * target preferences as a launcher component, with a "google:" prefix that no component can have.
 * Device (OPD2515 ColorOS 17 CN, 2026-12-02): these three open and work from an ordinary app with no permission. Lens,
 * Search Live, AI Mode links and interpreter close themselves or fall back to the browser on this ROM; Gemini Live has
 * no public entry point. So only these are offered.
 */
final class GoogleAction {
    static final String PREFIX = "google:";
    /** Gemini Assistant: a voice session (GeminiSession, after the rebind), not an activity. */
    static final String GEMINI = PREFIX + "gemini";
    static final String GEMINI_LOCKED = PREFIX + "gemini_locked", GEMINI_UNLOCKED = PREFIX + "gemini_unlocked";
    static final String VOICE = PREFIX + "voice", SEARCH = PREFIX + "search", MUSIC = PREFIX + "music";
    /** Picker order under 구글 기능. */
    static final String[] ALL = {GEMINI_LOCKED, GEMINI_UNLOCKED, VOICE, SEARCH, MUSIC};

    private GoogleAction() {}

    static boolean is(String key) { return key != null && key.startsWith(PREFIX); }

    static boolean gemini(String key) { return GEMINI.equals(key) || GEMINI_LOCKED.equals(key) || GEMINI_UNLOCKED.equals(key); }
    static boolean locked(String key) { return GEMINI_LOCKED.equals(key); }

    /** Preserve old selections, whose lock policy came from the shared switch. Explicit variants are independent. */
    static String resolve(String key, boolean legacyLocked) {
        return GEMINI.equals(key) ? (legacyLocked ? GEMINI_LOCKED : GEMINI_UNLOCKED) : key;
    }

    static String label(String key) {
        return switch (key) {
            case GEMINI -> "Gemini Assistant";
            case GEMINI_LOCKED -> "Gemini Assistant (잠금 화면 호출 가능)";
            case GEMINI_UNLOCKED -> "Gemini Assistant (잠금 화면 호출 불가)";
            case VOICE -> "Google 음성 검색";
            case SEARCH -> "Google 검색";
            case MUSIC -> "노래 검색";
            default -> "알 수 없는 Google 기능";
        };
    }

    /** The activity intent of VOICE / SEARCH / MUSIC; null for GEMINI and unknown keys. */
    static Intent intent(String key) {
        String action = switch (key) {
            case VOICE -> ShizukuSetup.GOOGLE + ".action.CLASSIC_GSA_VOICE_SEARCH";
            case SEARCH -> "android.search.action.GLOBAL_SEARCH";
            // Song search asks once for the Google app's notification permission (its result comes as a notification).
            case MUSIC -> ShizukuSetup.GOOGLE + ".MUSIC_SEARCH";
            default -> null;
        };
        return action == null ? null : new Intent(action).setPackage(ShizukuSetup.GOOGLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }

    /** Starts VOICE / SEARCH / MUSIC; false when the Google app refuses or is missing. */
    static boolean start(Context context, String key) {
        Intent intent = intent(key);
        if (intent == null) return false;
        try { context.startActivity(intent); return true; }
        catch (RuntimeException unavailable) { return false; }
    }
}
