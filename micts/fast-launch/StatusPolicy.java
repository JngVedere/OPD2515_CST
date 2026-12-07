package dev.padhelper.fastcts;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Pure settings-status and last-attempt policy (no Android types; Test-NativeBar.ps1 runs it with only the JDK).
 * Readiness says what is configured and listening. Attempt records say how far this app's own request got:
 * a Gemini showSession acceptance or a MiCTS/app startActivity handoff is never reported as a visible window.
 * One record per pathway (newest only), main thread only: id, start/update wall time, outcome, input, detail.
 * Callers store only fixed app strings and exception class names: no log lines, screen text or app content.
 */
final class StatusPolicy {
    static final int PENDING = 0, CANCELLED = 1, FAILED = 2, HANDED_OFF = 3, ACCEPTED = 4;
    private static final String[] OUTCOMES = {"진행 중", "취소됨", "실패",
        "실행 요청 전달됨 (화면 표시 확인 불가)", "요청 수락됨 (창 표시 확인 불가)"};
    /** A step with no later result after this long was interrupted (blocked launch, killed process). */
    static final long INTERRUPTED = 10000;

    private StatusPolicy() {}

    /**
     * Selected voice interaction service: not Google, Google but its service component is missing/disabled, or Google
     * installed and enabled. Configuration only: whether the system binding is live cannot be seen without dumpsys.
     */
    static final int GOOGLE_NONE = 0, GOOGLE_UNAVAILABLE = 1, GOOGLE_READY = 2;
    private static final String CONFIG_ONLY = " · Google 설정 확인됨, 실제 연결 상태는 확인 불가";

    private static String googleProblem(int google) {
        return google == GOOGLE_NONE ? "기본 어시스턴트를 Google로 선택해야 합니다"
            : "선택된 Google 음성 서비스가 설치되지 않았거나 사용 중지됨 (Google 앱 확인)";
    }

    /**
     * ColorOS "제스처 안내 막대 숨기기" as observed read-only in secure gesture_side_hide_bar_prevention_enable (OPD2515: 1 hidden, 0 shown;
     * ColorOS then drops the bar's long-press option, so the bar trigger cannot work).
     * Missing, unreadable or any other value is unknown, never assumed shown.
     * GESTURE_TASKBAR: system enable_launcher_taskbar is exactly "1"; the launcher's taskbar bar reports the hold itself
     * (observed even with the gesture bar hidden), so the hide setting is not an error. Any other taskbar value keeps the old rules.
     */
    static final int GESTURE_SHOWN = 0, GESTURE_HIDDEN = 1, GESTURE_UNKNOWN = 2, GESTURE_TASKBAR = 3, GESTURE_BUTTONS = 4;

    /** nav: OEM hide_navigationbar_enable; exactly "0" is 3-button navigation (home long press), where the gesture bar does not exist. */
    static int gestureBar(String value, String taskbar, String nav) {
        return "0".equals(nav) ? GESTURE_BUTTONS : gestureBar(value, taskbar);
    }

    static int gestureBar(String value, String taskbar) {
        if ("1".equals(taskbar)) return GESTURE_TASKBAR;
        return "0".equals(value) ? GESTURE_SHOWN : "1".equals(value) ? GESTURE_HIDDEN : GESTURE_UNKNOWN;
    }

    static final String BAR_IN_USE = "사용 중";

    /** Bottom trigger (touch area or ColorOS bar) readiness, first failing prerequisite first. The gesture bar only matters natively. */
    static String bar(boolean approved, boolean enabled, boolean live, boolean nativeMode, boolean secureWrite, boolean breenoOff,
            boolean logsPermitted, boolean logActive, boolean logWaiting, boolean ready, boolean cts, int google, int gestureBar) {
        if (!approved) return "접근성 설정 필요 · 접근성 설정에서 OpdCTS를 켜주세요";
        if (!enabled) return "꺼짐";
        if (!live) return "서비스 연결 대기 · 접근성 승인됨, 계속되면 접근성에서 껐다 다시 켜주세요";
        boolean buttons = gestureBar == GESTURE_BUTTONS;
        String where = nativeMode ? (buttons ? "3버튼 홈 버튼" : "ColorOS 기본 바") : "터치 영역";
        if (nativeMode) {
            if (gestureBar == GESTURE_HIDDEN)
                return "오류 · 제스처 안내 막대 숨기기가 켜져 있습니다.\n설정 → 시스템 및 업데이트 → 시스템 탐색에서 꺼주세요";
            if (!secureWrite) return "보안 설정 쓰기 권한 필요 · " + where;
            if (!breenoOff) return "Breeno 비활성화 필요 · " + where;
            if (!logsPermitted) return "기기 로그 권한 필요 · " + where;
            if (!logActive) return (logWaiting ? "기기 로그 확인 창에서 허용 대기 · " : "기기 로그 승인 필요 · ") + where;
            if (!ready) return "제스처 설정 확인 필요 · " + where;
        } else if (!ready) return "터치 영역 연결 대기 · 잠금 해제 후 다시 확인";
        if (cts && google != GOOGLE_READY) return where + " 감지 중 · 서클 투 서치: " + googleProblem(google);
        if (nativeMode && gestureBar != GESTURE_SHOWN && gestureBar != GESTURE_TASKBAR && !buttons)
            return where + " 감지 중 · 제스처 안내 막대가 보이는지 확인할 수 없습니다.\n설정 → 시스템 및 업데이트 → 시스템 탐색에서\n숨기기가 꺼져 있는지 확인해주세요";
        return BAR_IN_USE + " · " + where + " 감지 중" + (cts ? " · Google 설정됨, 실제 연결 상태는 확인 불가" : "")
            + (nativeMode && gestureBar == GESTURE_TASKBAR ? " · 작업 표시줄 기준" : "")
            + (!nativeMode && buttons ? "\n3버튼 탐색에서 최근 앱 버튼을 가리면 터치 영역 위치를 옮겨주세요" : "");
    }

    /** Power long press -> small Gemini readiness. Breeno is not a prerequisite here; WSS only enables the per-press rebind. */
    static String power(boolean powerOn, boolean approved, boolean live, boolean logsPermitted, boolean logActive,
            boolean logWaiting, int google, boolean secureWrite) {
        if (!powerOn) return "꺼짐";
        if (!approved) return "접근성 설정 필요";
        if (!live) return "접근성 서비스 연결 대기";
        if (!logsPermitted) return "기기 로그 권한 필요 · 최초 ADB 설정 안내 참고";
        if (!logActive) return logWaiting ? "기기 로그 확인 창에서 허용 대기" : "기기 로그 승인 필요 · 위쪽 안내를 눌러 승인해주세요";
        if (google != GOOGLE_READY) return "Gemini 요청 불가 · " + googleProblem(google);
        return "감지 중" + CONFIG_ONLY
            + (secureWrite ? "" : " (보안 설정 쓰기 권한 없음: Google 재연결 생략)");
    }

    /** Why LogTrigger.powerLaunch would refuse (same conditions), or null when it allows the request. */
    static String powerBlocked(boolean power, boolean granted, boolean interactive, boolean locked, boolean lockedAllowed,
            boolean active, long age) {
        if (!power) return "전원 버튼 옵션 꺼짐";
        if (!granted) return "접근성 승인 해제됨";
        if (!interactive) return "화면 꺼짐";
        if (locked && !lockedAllowed) return "잠금 상태 (잠금 화면 호출 옵션 꺼짐 또는 요청 중 변경)";
        if (!active) return "기기 로그 연결 끊김";
        if (age < 0 || age > LogTrigger.POWER_LAUNCH_AGE) return "요청 시간 초과 (" + age + "ms)";
        return null;
    }

    /** ApplicationExitInfo.REASON_OTHER ("OTHER KILLS BY SYSTEM"). */
    static final int EXIT_OTHER = 13;

    private static final java.util.regex.Pattern OPLUS_KILL = java.util.regex.Pattern.compile("o-(kill|stop)\\((\\d{1,4})\\)");

    enum Cleanup { NONE, RECENTS_CLEAR_ALL, RECENTS_CARD, SYSTEM }

    /** ColorOS reports the cleanup path, without identifying who asked it to remove a card. */
    static Cleanup cleanup(int reason, String description) {
        if (reason != EXIT_OTHER || description == null) return Cleanup.NONE;
        var match = OPLUS_KILL.matcher(description);
        if (!match.find() || !"kill".equals(match.group(1))) return Cleanup.NONE;
        return switch (Integer.parseInt(match.group(2))) {
            case 2 -> Cleanup.RECENTS_CLEAR_ALL;
            case 40 -> Cleanup.RECENTS_CARD;
            case 1, 5, 6, 17, 24, 32, 33, 37, 38, 392 -> Cleanup.SYSTEM;
            default -> Cleanup.NONE;
        };
    }

    /**
     * 최근 실행 기록's diagnosis line for the newest ApplicationExitInfo of this app. ColorOS cleanups (reason 13) carry
     * "o-kill(N)": N is Athena's clean type (device, Athena.apk v1.a table, 2026-11-28: 2 one-key clean = 모두 닫기,
     * 40 swipe-up clean = recents card, 32/33/392 low-memory clean, 3 deep clean, 1/24 screen-off/on clean, 37/38 super
     * power saving, 5/6/17 GuardElf background management). The raw code stays in parentheses for reports.
     */
    static String exitLabel(int reason, String description) {
        if (reason == EXIT_OTHER && description != null) {
            java.util.regex.Matcher m = OPLUS_KILL.matcher(description);
            if (m.find()) {
                String code = "o-" + m.group(1) + " " + m.group(2);
                if ("stop".equals(m.group(1))) return "ColorOS가 앱을 중지함 (" + code + ")";
                switch (Integer.parseInt(m.group(2))) {
                    case 2: return "최근 앱 '모두 닫기' (" + code + ")";
                    case 40: return "ColorOS 최근 앱 카드 정리 (" + code + ")";
                    case 32: case 33: case 392: return "메모리 부족 정리 (" + code + ")";
                    case 3: return "딥 클린 정리 (" + code + ")";
                    case 1: case 24: case 37: case 38: return "절전·화면 정리 (" + code + ")";
                    case 5: case 6: case 17: return "백그라운드 관리 정리 (" + code + ")";
                    default: return "ColorOS 정리 (" + code + ")";
                }
            }
        }
        switch (reason) {
            case 1: return "앱이 스스로 종료";
            case 2: return "시스템 신호로 종료";
            case 3: return "메모리 부족 (Android)";
            case 4: case 5: return "앱 오류";
            case 6: return "응답 없음 (ANR)";
            case 7: return "초기화 실패";
            case 8: return "권한 변경";
            case 9: return "리소스 과다 사용";
            case 10: return "강제 종료";
            case 11: return "사용자가 중지";
            case 12: return "연결된 프로세스 종료";
            case EXIT_OTHER: return "시스템이 종료";
            case 14: return "동결 중 종료";
            case 15: return "앱 상태 변경";
            case 16: return "앱 업데이트";
            default: return "기타 (사유 " + reason + ")";
        }
    }

    /** Starts the newest record for one pathway; any older record (and its late callbacks) is superseded. */
    static String begin(String stored, long now, int outcome, String source, String detail) {
        Record old = parse(stored);
        return encode(old == null ? 1 : old.id + 1, now, now, outcome, source, detail);
    }

    /** Next state, or null if this callback is stale: another attempt started, or this one already has a result. */
    static String update(String stored, long id, long now, int outcome, String detail) {
        Record current = parse(stored);
        if (current == null || current.id != id || current.outcome != PENDING) return null;
        return encode(id, current.started, now, outcome, current.source, detail);
    }

    static long id(String stored) { Record record = parse(stored); return record == null ? 0 : record.id; }

    /** One short status line. */
    static String summary(String stored, long now) {
        Record record = parse(stored);
        if (record == null) return "기록 없음";
        return time("HH:mm:ss", record.started) + " · " + result(record, now);
    }

    /** Read-only detail dialog text. */
    static String detail(String stored, long now) {
        Record record = parse(stored);
        if (record == null) return "기록 없음";
        return "시각  " + time("yyyy-MM-dd HH:mm:ss", record.started)
            + "\n입력  " + record.source
            + "\n결과  " + result(record, now)
            // One part per line (user request: no mid-phrase wraps), indented under the 내용 label.
            + "\n내용  " + (record.detail + (interrupted(record, now) ? " · 이후 결과가 기록되지 않음 (실행 차단 또는 앱 종료 가능)" : ""))
                .replace(" · ", "\n         ");
    }

    private static boolean interrupted(Record record, long now) {
        return record.outcome == PENDING && Math.abs(now - record.updated) > INTERRUPTED;
    }

    private static String result(Record record, long now) {
        return interrupted(record, now) ? "결과 없음 (중단됨)" : OUTCOMES[record.outcome];
    }

    private static String time(String pattern, long millis) { return new SimpleDateFormat(pattern).format(new Date(millis)); }

    private static final class Record {
        final long id, started, updated;
        final int outcome;
        final String source, detail;
        Record(long id, long started, long updated, int outcome, String source, String detail) {
            this.id = id; this.started = started; this.updated = updated;
            this.outcome = outcome; this.source = source; this.detail = detail;
        }
    }

    private static String clean(String value) { return value == null ? "" : value.replace('\t', ' ').replace('\n', ' '); }

    private static String encode(long id, long started, long updated, int outcome, String source, String detail) {
        return id + "\t" + started + "\t" + updated + "\t" + outcome + "\t" + clean(source) + "\t" + clean(detail);
    }

    private static Record parse(String stored) {
        if (stored == null) return null;
        String[] f = stored.split("\t", -1);
        if (f.length != 6) return null;
        try {
            int outcome = Integer.parseInt(f[3]);
            long id = Long.parseLong(f[0]);
            if (id <= 0 || outcome < PENDING || outcome > ACCEPTED) return null;
            return new Record(id, Long.parseLong(f[1]), Long.parseLong(f[2]), outcome, f[4], f[5]);
        } catch (NumberFormatException invalid) { return null; }
    }

    /**
     * Device-log status row while the session is off: a refusal this boot (with its count and the automatic retry rule,
     * user wording) or a plain request. autoUsed/autoMax: automatic prompts used and allowed this boot.
     */
    static String logDeclined(long deniedAt, int denials, int autoUsed, int autoMax, long cooldown) {
        if (deniedAt <= 0) return "승인 필요 · 위쪽 안내를 눌러 승인해주세요";
        String head = "승인 거부됨 (이번 부팅 " + Math.max(1, denials) + "회) · ";
        if (autoUsed >= autoMax)
            return head + "자동 요청 " + autoMax + "회를 모두 사용했습니다.\n사용하려면 위쪽 안내를 눌러 직접 승인해주세요";
        return head + "자동 요청은 " + (cooldown / 1000) + "초마다 진행되며 최대 " + autoMax
            + "회까지 됩니다. 사용을 원하는 경우 수동으로 승인해주세요";
    }

    /** Optional update notification: one GitHub check per 24 h (Alerts). */
    static final long UPDATE_INTERVAL = 24L * 60 * 60 * 1000;

    /** Due when no check ran yet, the clock went backwards (never stuck in the future), or a full interval has passed. */
    static boolean updateCheckDue(long now, long lastCheck) {
        return lastCheck <= 0 || now < lastCheck || now - lastCheck >= UPDATE_INTERVAL;
    }
}
