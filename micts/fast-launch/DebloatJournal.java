package dev.padhelper.fastcts;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;

/**
 * The running or not yet acknowledged debloat batch, committed synchronously before each change and after each
 * package, so its result survives process death. Read back for display only: nothing is ever replayed.
 * Items are {label, package}.
 */
final class DebloatJournal {
    private static final String FILE = "debloat_journal";

    /** current: the package in flight (null = none); result: the final text (null = interrupted). */
    record Saved(long id, int from, String lines, String[] current, List<String[]> pending, String result) {}

    private DebloatJournal() {}

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** false = not persisted: the caller must not change anything. */
    static boolean start(Context context, long id, int from, List<String[]> items) {
        return store(context).edit().clear().putLong("id", id).putInt("from", from)
            .putString("pending", json(items)).putString("lines", "").commit();
    }

    /** Before the change: item in flight, rest still untouched. */
    static boolean begin(Context context, String[] item, List<String[]> rest) {
        return store(context).edit().putString("current", json(List.<String[]>of(item))).putString("pending", json(rest)).commit();
    }

    /** After the item: lines = every confirmed result so far. */
    static boolean complete(Context context, String lines) {
        return store(context).edit().remove("current").putString("lines", lines).commit();
    }

    static boolean finish(Context context, long id, String result) {
        SharedPreferences store = store(context);
        return store.getLong("id", 0) == id && store.edit().putString("result", result).commit();
    }

    /** Only the acknowledged batch; a newer one stays. */
    static void clear(Context context, long id) {
        SharedPreferences store = store(context);
        if (store.getLong("id", 0) == id && !store.edit().clear().commit())
            Log.w("PadDebloat", "Could not clear the debloat journal");
    }

    static Saved read(Context context) {
        SharedPreferences store = store(context);
        long id = store.getLong("id", 0);
        if (id == 0) return null;
        try {
            List<String[]> current = items(store.getString("current", null));
            return new Saved(id, store.getInt("from", 0), store.getString("lines", ""),
                current.isEmpty() ? null : current.get(0), items(store.getString("pending", null)),
                store.getString("result", null));
        } catch (JSONException | RuntimeException broken) {
            Log.w("PadDebloat", "Could not read the debloat journal", broken);
            return new Saved(id, 0, "", null, List.of(), "이전 처리 기록을 읽지 못했습니다. 앱 목록에서 현재 상태를 확인해주세요.");
        }
    }

    private static String json(List<String[]> items) {
        JSONArray array = new JSONArray();
        for (String[] item : items) array.put(new JSONArray().put(item[0]).put(item[1]));
        return array.toString();
    }

    private static List<String[]> items(String json) throws JSONException {
        List<String[]> items = new ArrayList<>();
        if (json == null) return items;
        JSONArray array = new JSONArray(json);
        for (int i = 0; i < array.length(); i++) {
            JSONArray item = array.getJSONArray(i);
            items.add(new String[]{item.getString(0), item.getString(1)});
        }
        return items;
    }
}
