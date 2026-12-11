package org.svaira.browser;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Local SQLite persistence for Bookmarks, History, Site Permissions, and Downloads.
 * Incognito navigation never writes to history.
 */
final class BrowserDatabase extends SQLiteOpenHelper {

    private static final String DB_NAME = "svaira_browser.db";
    private static final int DB_VERSION = 1;

    BrowserDatabase(Context ctx) {
        super(ctx.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "title TEXT NOT NULL,"
                + "url TEXT NOT NULL UNIQUE,"
                + "folder TEXT DEFAULT 'General',"
                + "created_at INTEGER NOT NULL)");

        db.execSQL("CREATE TABLE IF NOT EXISTS history ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "title TEXT,"
                + "url TEXT NOT NULL UNIQUE,"
                + "domain TEXT,"
                + "visit_count INTEGER DEFAULT 1,"
                + "visited_at INTEGER NOT NULL)");

        db.execSQL("CREATE TABLE IF NOT EXISTS site_permissions ("
                + "origin TEXT PRIMARY KEY,"
                + "adblock INTEGER DEFAULT 1,"
                + "desktop_mode INTEGER DEFAULT 0,"
                + "dark_web INTEGER DEFAULT 0,"
                + "js_enabled INTEGER DEFAULT 1,"
                + "popups INTEGER DEFAULT 0,"
                + "location INTEGER DEFAULT 0,"
                + "camera INTEGER DEFAULT 0,"
                + "mic INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS downloads ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "dm_id INTEGER,"
                + "filename TEXT NOT NULL,"
                + "url TEXT NOT NULL,"
                + "mime_type TEXT,"
                + "status TEXT DEFAULT 'Downloading',"
                + "created_at INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    static String originOf(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            if (host == null || host.isEmpty()) return "";
            String scheme = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "https";
            return scheme + "://" + host.toLowerCase(Locale.US);
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- Bookmarks ----------------
    void upsertBookmark(String title, String url, String folder) {
        if (url == null || url.trim().isEmpty() || url.startsWith("app://")) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("title", (title == null || title.trim().isEmpty()) ? url : title.trim());
        cv.put("url", url.trim());
        cv.put("folder", (folder == null || folder.trim().isEmpty()) ? "General" : folder.trim());
        cv.put("created_at", System.currentTimeMillis());
        db.insertWithOnConflict("bookmarks", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    void removeBookmark(String url) {
        if (url == null) return;
        getWritableDatabase().delete("bookmarks", "url=?", new String[]{url.trim()});
    }

    boolean isBookmarked(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM bookmarks WHERE url=? LIMIT 1", new String[]{url.trim()})) {
            return c.moveToFirst();
        }
    }

    JSONArray getBookmarksJson(String query) {
        JSONArray arr = new JSONArray();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        String sql = q.isEmpty()
                ? "SELECT id,title,url,folder,created_at FROM bookmarks ORDER BY created_at DESC LIMIT 200"
                : "SELECT id,title,url,folder,created_at FROM bookmarks WHERE LOWER(title) LIKE ? OR LOWER(url) LIKE ? ORDER BY created_at DESC LIMIT 200";
        String[] args = q.isEmpty() ? null : new String[]{"%" + q + "%", "%" + q + "%"};
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("title", c.getString(1));
                o.put("url", c.getString(2));
                o.put("folder", c.getString(3));
                o.put("createdAt", c.getLong(4));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    // ---------------- History ----------------
    void recordHistory(String title, String url) {
        if (url == null || url.trim().isEmpty() || url.startsWith("app://")) return;
        String cleanUrl = url.trim();
        String domain = AdBlocker.extractHost(cleanUrl);
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT visit_count FROM history WHERE url=? LIMIT 1", new String[]{cleanUrl})) {
            if (c.moveToFirst()) {
                int count = c.getInt(0) + 1;
                ContentValues cv = new ContentValues();
                if (title != null && !title.trim().isEmpty()) cv.put("title", title.trim());
                cv.put("visit_count", count);
                cv.put("visited_at", now);
                db.update("history", cv, "url=?", new String[]{cleanUrl});
                return;
            }
        }
        ContentValues cv = new ContentValues();
        cv.put("title", (title == null || title.trim().isEmpty()) ? domain : title.trim());
        cv.put("url", cleanUrl);
        cv.put("domain", domain);
        cv.put("visit_count", 1);
        cv.put("visited_at", now);
        db.insertWithOnConflict("history", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    JSONArray getHistoryJson(String query, int limit) {
        JSONArray arr = new JSONArray();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        String sql = q.isEmpty()
                ? "SELECT id,title,url,domain,visit_count,visited_at FROM history ORDER BY visited_at DESC LIMIT ?"
                : "SELECT id,title,url,domain,visit_count,visited_at FROM history WHERE LOWER(title) LIKE ? OR LOWER(url) LIKE ? ORDER BY visited_at DESC LIMIT ?";
        String[] args = q.isEmpty()
                ? new String[]{String.valueOf(limit)}
                : new String[]{"%" + q + "%", "%" + q + "%", String.valueOf(limit)};
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("title", c.getString(1));
                o.put("url", c.getString(2));
                o.put("domain", c.getString(3));
                o.put("visitCount", c.getInt(4));
                o.put("visitedAt", c.getLong(5));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    void clearHistory() {
        getWritableDatabase().delete("history", null, null);
    }

    void deleteHistoryEntry(String url) {
        if (url != null) getWritableDatabase().delete("history", "url=?", new String[]{url});
    }

    // ---------------- Site Permissions ----------------
    JSONObject getSitePermissions(String url) {
        String origin = originOf(url);
        JSONObject def = new JSONObject();
        try {
            def.put("origin", origin);
            def.put("adblock", true);
            def.put("desktopMode", false);
            def.put("darkWeb", false);
            def.put("jsEnabled", true);
            def.put("popups", false);
            def.put("location", false);
            def.put("camera", false);
            def.put("mic", false);
            if (origin.isEmpty()) return def;

            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT adblock,desktop_mode,dark_web,js_enabled,popups,location,camera,mic FROM site_permissions WHERE origin=? LIMIT 1",
                    new String[]{origin})) {
                if (c.moveToFirst()) {
                    def.put("adblock", c.getInt(0) == 1);
                    def.put("desktopMode", c.getInt(1) == 1);
                    def.put("darkWeb", c.getInt(2) == 1);
                    def.put("jsEnabled", c.getInt(3) == 1);
                    def.put("popups", c.getInt(4) == 1);
                    def.put("location", c.getInt(5) == 1);
                    def.put("camera", c.getInt(6) == 1);
                    def.put("mic", c.getInt(7) == 1);
                }
            }
        } catch (Exception ignored) {}
        return def;
    }

    void saveSitePermissionFlag(String url, String flagName, boolean value) {
        String origin = originOf(url);
        if (origin.isEmpty() || flagName == null) return;
        String col;
        switch (flagName) {
            case "adblock": col = "adblock"; break;
            case "desktopMode": col = "desktop_mode"; break;
            case "darkWeb": col = "dark_web"; break;
            case "jsEnabled": col = "js_enabled"; break;
            case "popups": col = "popups"; break;
            case "location": col = "location"; break;
            case "camera": col = "camera"; break;
            case "mic": col = "mic"; break;
            default: return;
        }
        JSONObject cur = getSitePermissions(url);
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("origin", origin);
        cv.put("adblock", cur.optBoolean("adblock", true) ? 1 : 0);
        cv.put("desktop_mode", cur.optBoolean("desktopMode", false) ? 1 : 0);
        cv.put("dark_web", cur.optBoolean("darkWeb", false) ? 1 : 0);
        cv.put("js_enabled", cur.optBoolean("jsEnabled", true) ? 1 : 0);
        cv.put("popups", cur.optBoolean("popups", false) ? 1 : 0);
        cv.put("location", cur.optBoolean("location", false) ? 1 : 0);
        cv.put("camera", cur.optBoolean("camera", false) ? 1 : 0);
        cv.put("mic", cur.optBoolean("mic", false) ? 1 : 0);
        cv.put(col, value ? 1 : 0);
        db.insertWithOnConflict("site_permissions", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ---------------- Downloads ----------------
    long recordDownload(long dmId, String filename, String url, String mimeType, String status) {
        ContentValues cv = new ContentValues();
        cv.put("dm_id", dmId);
        cv.put("filename", filename);
        cv.put("url", url);
        cv.put("mime_type", mimeType == null ? "" : mimeType);
        cv.put("status", status == null ? "Downloading" : status);
        cv.put("created_at", System.currentTimeMillis());
        return getWritableDatabase().insert("downloads", null, cv);
    }

    void updateDownloadStatus(long dmId, String status) {
        ContentValues cv = new ContentValues();
        cv.put("status", status);
        getWritableDatabase().update("downloads", cv, "dm_id=?", new String[]{String.valueOf(dmId)});
    }

    JSONArray getDownloadsJson() {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,dm_id,filename,url,mime_type,status,created_at FROM downloads ORDER BY created_at DESC LIMIT 100",
                null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("id", c.getLong(0));
                o.put("dmId", c.getLong(1));
                o.put("filename", c.getString(2));
                o.put("url", c.getString(3));
                o.put("mimeType", c.getString(4));
                o.put("status", c.getString(5));
                o.put("createdAt", c.getLong(6));
                arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr;
    }

    void deleteDownloadRecord(long id) {
        getWritableDatabase().delete("downloads", "id=?", new String[]{String.valueOf(id)});
    }
}
