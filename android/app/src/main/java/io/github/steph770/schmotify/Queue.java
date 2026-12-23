package io.github.steph770.schmotify;

import android.content.Context;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Die laufende Warteschlange, wie sie die Oberfläche geschickt hat. Überlebt das Beenden der App. */
final class Queue {
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor();
    long id;
    JSONArray items = new JSONArray();

    static Queue parse(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        Queue q = new Queue();
        q.id = o.getLong("qid");
        q.items = o.getJSONArray("items");
        return q;
    }

    String json() { try { return new JSONObject().put("qid", id).put("items", items).toString(); } catch (JSONException e) { return "null"; } }

    static Queue load(Context c) {
        try { return parse(new String(Files.readAllBytes(file(c).toPath()), StandardCharsets.UTF_8)); } catch (Exception e) { return new Queue(); }
    }

    void save(Context c) {
        final String s = json();
        final File f = file(c);
        DISK.execute(() -> {
            File t = new File(f.getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(t)) { o.write(s.getBytes(StandardCharsets.UTF_8)); } catch (Exception e) { return; }
            t.renameTo(f);
        });
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "queue.json"); }
}
