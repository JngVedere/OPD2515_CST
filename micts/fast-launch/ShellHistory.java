package dev.padhelper.fastcts;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Local command text and optional names. Command output is never persisted. */
final class ShellHistory {
    private static final int LIMIT = 50;
    static final int MAX_NAME = 100;
    static final class Entry {
        final String command;
        boolean pinned;
        String name = "";
        Entry(String command, boolean pinned) { this.command = command; this.pinned = pinned; }
    }
    private final SharedPreferences saved;
    private final List<Entry> entries = new ArrayList<>();

    ShellHistory(Context context) {
        saved = context.getSharedPreferences("shell_history", Context.MODE_PRIVATE);
        try {
            JSONArray array = new JSONArray(saved.getString("commands", "[]"));
            for (int i = 0; i < array.length() && entries.size() < LIMIT; i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String command = item.optString("command", "");
                if (!command.trim().isEmpty() && command.length() <= ShellSession.MAX_COMMAND && command.indexOf('\0') < 0) {
                    Entry entry = new Entry(command, item.optBoolean("pinned", false));
                    entry.name = normalizedName(item.optString("name", ""));
                    entries.add(entry);
                }
            }
        } catch (JSONException malformed) { /* Keep the input screen usable if a previous history is corrupt. */ }
    }

    List<Entry> ordered() {
        List<Entry> result = new ArrayList<>(entries);
        result.sort((a, b) -> Boolean.compare(b.pinned, a.pinned)); // stable: recency within each group
        return result;
    }

    boolean add(String command) {
        Entry item = null;
        for (Entry entry : entries) if (entry.command.equals(command)) { item = entry; break; }
        if (item != null) entries.remove(item);
        else if (entries.size() == LIMIT) {
            int last = entries.size() - 1;
            while (last >= 0 && entries.get(last).pinned) last--;
            if (last < 0) return false;
            entries.remove(last);
        }
        entries.add(0, item == null ? new Entry(command, false) : item);
        save();
        return true;
    }

    void remove(Entry entry) { entries.remove(entry); save(); }
    void pin(Entry entry) { entry.pinned = !entry.pinned; save(); }
    void rename(Entry entry, String name) { entry.name = normalizedName(name); save(); }
    void clear() { entries.clear(); save(); }

    private static String normalizedName(String value) {
        String name = value.trim();
        return name.length() <= MAX_NAME ? name : name.substring(0, MAX_NAME);
    }

    private void save() {
        JSONArray array = new JSONArray();
        for (Entry entry : entries) try {
            array.put(new JSONObject().put("command", entry.command).put("pinned", entry.pinned).put("name", entry.name));
        } catch (JSONException invalid) { throw new IllegalStateException(invalid); }
        saved.edit().putString("commands", array.toString()).apply();
    }
}
