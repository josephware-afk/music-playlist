import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Main.java - a tiny web server written with Java's built-in HttpServer.
 *   - serves the web page from the "web" folder
 *   - exposes a small REST API under /api/ that controls the PlaylistLinked (doubly linked list)
 *
 * Run:  java -cp out Main        then open http://localhost:8080
 */
public class Main {

    public static void main(String[] args) throws IOException {
        System.setProperty("java.net.useSystemProxies", "true");     // work behind school/office proxies
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Path web = Paths.get("web").toAbsolutePath().normalize();
        PlaylistLinked playlist = new PlaylistLinked(Paths.get("playlist.tsv"));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/api/", ex -> handleApi(ex, playlist));
        server.createContext("/", ex -> serveStatic(ex, web));
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("Music Playlist is running -> http://localhost:" + port);
        System.out.println("Press Ctrl+C to stop.");
    }

    // ------------------------------------------------------------ API
    private static void handleApi(HttpExchange ex, PlaylistLinked playlist) throws IOException {
        try {
            String method = ex.getRequestMethod();
            String[] parts = ex.getRequestURI().getPath().substring("/api/".length()).split("/");
            Map<String, String> params = parseForm(ex.getRequestURI().getRawQuery());
            params.putAll(parseForm(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));

            // GET /api/songs?q=...
            if (method.equals("GET") && parts.length == 1 && parts[0].equals("songs")) {
                List<Song> list = playlist.list(params.get("q"));
                StringBuilder sb = new StringBuilder("[");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(list.get(i).toJson());
                }
                json(ex, 200, sb.append(']').toString());

            // GET /api/online?q=...   -> search songs on the internet (iTunes Search API)
            } else if (method.equals("GET") && parts[0].equals("online")) {
                String q = params.getOrDefault("q", "").trim();
                if (q.length() < 2) { json(ex, 400, "{\"ok\":false,\"error\":\"Type at least 2 letters to search\"}"); return; }
                try {
                    json(ex, 200, OnlineSearch.searchJson(cut(q, 100), 20));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    json(ex, 502, "{\"ok\":false,\"error\":\"Search was interrupted\"}");
                } catch (IOException e) {
                    json(ex, 502, "{\"ok\":false,\"error\":\"Could not reach the online music services. Details: " + Song.esc(String.valueOf(e.getMessage())) + "\"}");
                }

            // GET /api/stream?url=...  -> plays an online preview through this server (same origin, so the visualizer works)
            } else if (method.equals("GET") && parts[0].equals("stream")) {
                streamAudio(ex, params.get("url"));

            // GET /api/stats
            } else if (method.equals("GET") && parts[0].equals("stats")) {
                json(ex, 200, playlist.statsJson());

            // POST /api/songs  (title, artist, genre, duration)
            } else if (method.equals("POST") && parts.length == 1 && parts[0].equals("songs")) {
                String title = params.getOrDefault("title", "").trim();
                if (title.isEmpty()) { json(ex, 400, "{\"ok\":false,\"error\":\"Title is required\"}"); return; }
                String artist = params.getOrDefault("artist", "").trim();
                String genre  = params.getOrDefault("genre", "").trim();
                int duration  = clamp(parseInt(params.get("duration"), 180), 10, 7200);
                String where  = params.getOrDefault("where", "end");
                int position  = parseInt(params.get("position"), 0);
                int afterId   = parseInt(params.get("afterId"), -1);
                String t = cut(title, 80), a = cut(artist.isEmpty() ? "Unknown Artist" : artist, 60),
                       g = cut(genre.isEmpty() ? "Other" : genre, 30);
                // songs found online bring a preview link and cover image (only Apple's own hosts are accepted)
                String preview = params.getOrDefault("previewUrl", "").trim();
                String artwork = params.getOrDefault("artwork", "").trim();
                if (!OnlineSearch.isAllowedMediaUrl(preview)) preview = "";
                if (!OnlineSearch.isAllowedMediaUrl(artwork)) artwork = "";
                Song s = where.equals("after") ? playlist.insertAfter(afterId, t, a, g, duration, preview, artwork)
                                               : playlist.add(t, a, g, duration, where, position, preview, artwork);
                if (s == null) { json(ex, 404, "{\"ok\":false,\"error\":\"Song to insert after was not found\"}"); return; }
                json(ex, 201, "{\"ok\":true,\"song\":" + s.toJson() + "}");

            // DELETE /api/songs/{id}
            } else if (method.equals("DELETE") && parts.length == 2 && parts[0].equals("songs")) {
                boolean ok = playlist.removeById(parseInt(parts[1], -1));
                json(ex, ok ? 200 : 404, "{\"ok\":" + ok + "}");

            // POST /api/songs/{id}/favorite
            } else if (method.equals("POST") && parts.length == 3 && parts[2].equals("favorite")) {
                boolean ok = playlist.toggleFavorite(parseInt(parts[1], -1));
                json(ex, ok ? 200 : 404, "{\"ok\":" + ok + "}");

            // POST /api/move  (from, to)  -> positions in the linked list
            } else if (method.equals("POST") && parts[0].equals("move")) {
                boolean ok = playlist.move(parseInt(params.get("from"), -1), parseInt(params.get("to"), -1));
                json(ex, ok ? 200 : 400, "{\"ok\":" + ok + "}");

            // POST /api/removeFirst | /api/removeLast
            } else if (method.equals("POST") && parts[0].equals("removeFirst")) {
                boolean ok = playlist.removeFirst();
                json(ex, ok ? 200 : 404, "{\"ok\":" + ok + "}");
            } else if (method.equals("POST") && parts[0].equals("removeLast")) {
                boolean ok = playlist.removeLast();
                json(ex, ok ? 200 : 404, "{\"ok\":" + ok + "}");

            // POST /api/reverse  |  /api/sort
            } else if (method.equals("POST") && parts[0].equals("reverse")) {
                playlist.reverse();
                json(ex, 200, "{\"ok\":true}");
            } else if (method.equals("POST") && parts[0].equals("sort")) {
                playlist.sortByTitle();
                json(ex, 200, "{\"ok\":true}");

            // POST /api/shuffle
            } else if (method.equals("POST") && parts[0].equals("shuffle")) {
                playlist.shuffle();
                json(ex, 200, "{\"ok\":true}");

            } else {
                json(ex, 404, "{\"ok\":false,\"error\":\"Unknown endpoint\"}");
            }
        } catch (Exception e) {
            json(ex, 500, "{\"ok\":false,\"error\":\"" + Song.esc(String.valueOf(e.getMessage())) + "\"}");
        }
    }

    // ------------------------------------------------------------ online audio preview
    private static void streamAudio(HttpExchange ex, String url) throws IOException {
        if (url == null || !OnlineSearch.isAllowedMediaUrl(url)) {
            json(ex, 400, "{\"ok\":false,\"error\":\"Link not allowed\"}"); return;
        }
        byte[] data;
        try {
            data = OnlineSearch.fetchAudio(url);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            json(ex, 502, "{\"ok\":false,\"error\":\"Interrupted\"}"); return;
        } catch (IOException e) {
            System.err.println("Could not load preview audio: " + OnlineSearch.describe(e) + "  <- " + url);
            json(ex, 502, "{\"ok\":false,\"error\":\"Could not load the audio: " + Song.esc(OnlineSearch.describe(e)) + "\"}"); return;
        }
        int len = data.length, start = 0, end = len - 1;
        boolean partial = false;
        String range = ex.getRequestHeaders().getFirst("Range");
        if (range != null && range.startsWith("bytes=")) {
            String[] r = range.substring(6).split("-", -1);
            try {
                if (r[0].isEmpty() && r.length > 1 && !r[1].isEmpty()) {          // bytes=-500 (last 500 bytes)
                    start = Math.max(0, len - Integer.parseInt(r[1]));
                } else if (!r[0].isEmpty()) {                                       // bytes=100-  or  bytes=100-200
                    start = Integer.parseInt(r[0]);
                    if (r.length > 1 && !r[1].isEmpty()) end = Math.min(end, Integer.parseInt(r[1]));
                }
                partial = true;
            } catch (NumberFormatException ignore) { start = 0; end = len - 1; }
            if (partial && (start > end || start >= len)) {
                ex.getResponseHeaders().set("Content-Range", "bytes */" + len);
                ex.sendResponseHeaders(416, -1); ex.close(); return;
            }
        }
        byte[] body = java.util.Arrays.copyOfRange(data, start, end + 1);
        ex.getResponseHeaders().set("Content-Type", url.contains(".mp3") ? "audio/mpeg" : "audio/mp4");
        ex.getResponseHeaders().set("Accept-Ranges", "bytes");
        ex.getResponseHeaders().set("Cache-Control", "private, max-age=3600");
        if (partial) ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + len);
        ex.sendResponseHeaders(partial ? 206 : 200, body.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(body); }
    }

    // ------------------------------------------------------------ static files
    private static void serveStatic(HttpExchange ex, Path web) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        Path file = web.resolve(path.substring(1)).normalize();
        if (!file.startsWith(web) || !Files.isRegularFile(file)) {     // blocks ../ tricks
            send(ex, 404, "text/plain; charset=utf-8", "404 Not Found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String name = file.getFileName().toString();
        String type = name.endsWith(".html") ? "text/html; charset=utf-8"
                    : name.endsWith(".css")  ? "text/css; charset=utf-8"
                    : name.endsWith(".js")   ? "application/javascript; charset=utf-8"
                    : name.endsWith(".svg")  ? "image/svg+xml"
                    : "application/octet-stream";
        send(ex, 200, type, Files.readAllBytes(file));
    }

    // ------------------------------------------------------------ helpers
    private static void json(HttpExchange ex, int code, String body) throws IOException {
        send(ex, code, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int code, String type, byte[] bytes) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private static Map<String, String> parseForm(String s) {
        Map<String, String> map = new HashMap<>();
        if (s == null || s.isEmpty()) return map;
        for (String pair : s.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) continue;
            map.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return map;
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }
    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }
}
