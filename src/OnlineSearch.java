import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OnlineSearch.java - finds songs on the internet using Apple's free iTunes Search API
 * (no account and no API key needed).  Each result has a title, artist, genre, length,
 * a cover image and a 30-second audio preview.
 *
 * Also contains a tiny JSON reader (so the project still needs no libraries) and a small
 * cache for the preview audio, which the server streams to the browser itself.
 */
public class OnlineSearch {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .proxy(java.net.ProxySelector.getDefault())      // uses your computer's proxy when java.net.useSystemProxies=true
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Search the iTunes catalogue and return a JSON array string for the browser. */
    public static String searchJson(String query, int limit) throws IOException, InterruptedException {
        String itunesError, deezerError;
        try {
            return itunesJson(query, limit);
        } catch (IOException e) {
            itunesError = describe(e);
        }
        try {
            return deezerJson(query, limit);
        } catch (IOException e) {
            deezerError = describe(e);
        }
        throw new IOException("iTunes: " + itunesError + " | Deezer: " + deezerError);
    }

    static String describe(Exception e) {
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : " (" + m + ")");
    }

    private static String itunesJson(String query, int limit) throws IOException, InterruptedException {
        String url = "https://itunes.apple.com/search?media=music&entity=song&limit=" + limit
                + "&term=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", "PlaylistHub/1.0")
                .GET().build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() != 200) throw new IOException("Music service answered " + res.statusCode());
        return toResultsJson(res.body());
    }

    private static String deezerJson(String query, int limit) throws IOException, InterruptedException {
        String url = "https://api.deezer.com/search?limit=" + limit
                + "&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", "PlaylistHub/1.0")
                .GET().build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() != 200) throw new IOException("Music service answered " + res.statusCode());
        return deezerToResultsJson(res.body());
    }

    /** Deezer answer -> the same small JSON the web page already understands. */
    static String deezerToResultsJson(String raw) {
        Object root = new Json(raw).parse();
        StringBuilder sb = new StringBuilder("[");
        int n = 0;
        if (root instanceof Map<?, ?> m && m.get("data") instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> r)) continue;
                String preview = str(r.get("preview"));
                String title = str(r.get("title"));
                if (preview.isEmpty() || title.isEmpty()) continue;
                String artist = r.get("artist") instanceof Map<?, ?> a ? str(a.get("name")) : "";
                Map<?, ?> alb = r.get("album") instanceof Map<?, ?> a ? a : Map.of();
                long sec = r.get("duration") instanceof Number num ? num.longValue() : 180;
                if (n++ > 0) sb.append(',');
                sb.append("{\"title\":\"").append(Song.esc(title))
                  .append("\",\"artist\":\"").append(Song.esc(artist))
                  .append("\",\"album\":\"").append(Song.esc(str(alb.get("title"))))
                  .append("\",\"genre\":\"\",\"duration\":").append(Math.max(10, sec))
                  .append(",\"previewUrl\":\"").append(Song.esc(preview))
                  .append("\",\"artwork\":\"").append(Song.esc(str(alb.get("cover_medium")))).append("\"}");
            }
        }
        return sb.append(']').toString();
    }

    /** Turn the raw iTunes answer into the small JSON the web page needs. Separate so it can be tested offline. */
    static String toResultsJson(String raw) {
        Object root = new Json(raw).parse();
        StringBuilder sb = new StringBuilder("[");
        int n = 0;
        if (root instanceof Map<?, ?> m && m.get("results") instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> r)) continue;
                String preview = str(r.get("previewUrl"));
                String title = str(r.get("trackName"));
                if (preview.isEmpty() || title.isEmpty()) continue;       // nothing to play -> skip
                long ms = r.get("trackTimeMillis") instanceof Number num ? num.longValue() : 180000;
                String art = str(r.get("artworkUrl100")).replace("100x100", "200x200");
                if (n++ > 0) sb.append(',');
                sb.append("{\"title\":\"").append(Song.esc(title))
                  .append("\",\"artist\":\"").append(Song.esc(str(r.get("artistName"))))
                  .append("\",\"album\":\"").append(Song.esc(str(r.get("collectionName"))))
                  .append("\",\"genre\":\"").append(Song.esc(str(r.get("primaryGenreName"))))
                  .append("\",\"duration\":").append(Math.max(10, ms / 1000))
                  .append(",\"previewUrl\":\"").append(Song.esc(preview))
                  .append("\",\"artwork\":\"").append(Song.esc(art)).append("\"}");
            }
        }
        return sb.append(']').toString();
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    // ------------------------------------------------------------ audio preview proxy

    /** Only Apple's own preview/cover hosts may be fetched, so the proxy cannot be abused. */
    public static boolean isAllowedMediaUrl(String url) {
        try {
            URI u = URI.create(url);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
            return "https".equals(u.getScheme())
                    && (host.endsWith(".mzstatic.com") || host.endsWith(".itunes.apple.com")
                        || host.endsWith(".dzcdn.net") || host.endsWith(".deezer.com"));
        } catch (Exception e) {
            return false;
        }
    }

    // keeps the last few previews in memory (about 1 MB each) so seeking does not download again
    private static final Map<String, byte[]> CACHE = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> e) { return size() > 20; }
    };

    public static byte[] fetchAudio(String url) throws IOException, InterruptedException {
        synchronized (CACHE) {
            byte[] hit = CACHE.get(url);
            if (hit != null) return hit;
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(25))
                .header("User-Agent", "PlaylistHub/1.0")
                .header("Accept", "*/*")
                .GET().build();
        HttpResponse<byte[]> res = null;
        IOException last = null;
        for (int attempt = 0; attempt < 2 && res == null; attempt++) {       // one retry for a flaky connection
            try { res = HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray()); }
            catch (IOException e) { last = e; }
        }
        if (res == null) throw last;
        if (res.statusCode() != 200 && res.statusCode() != 206) throw new IOException("Audio server answered " + res.statusCode());
        byte[] data = res.body();
        if (data.length < 1000) throw new IOException("Audio server sent only " + data.length + " bytes");
        synchronized (CACHE) { CACHE.put(url, data); }
        return data;
    }

    // ------------------------------------------------------------ minimal JSON reader

    /** Reads JSON into Map / List / String / Double / Boolean / null. Enough for the iTunes answer. */
    static final class Json {
        private final String s;
        private int i = 0;
        Json(String s) { this.s = s; }

        Object parse() { ws(); Object v = value(); ws(); return v; }

        private Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (s.startsWith("true", i))  { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i))  { i += 4; return null; }
            return number();
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; ws();
            if (s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws(); String k = string(); ws(); expect(':');
                m.put(k, value()); ws();
                if (s.charAt(i) == ',') { i++; continue; }
                expect('}'); return m;
            }
        }

        private List<Object> array() {
            List<Object> l = new ArrayList<>();
            i++; ws();
            if (s.charAt(i) == ']') { i++; return l; }
            while (true) {
                l.add(value()); ws();
                if (s.charAt(i) == ',') { i++; continue; }
                expect(']'); return l;
            }
        }

        private String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u': sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                    default:  sb.append(e);            // \" \\ \/
                }
            }
        }

        private Double number() {
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (st == i) throw new IllegalStateException("Bad JSON at position " + i);
            return Double.valueOf(s.substring(st, i));
        }

        private void expect(char c) {
            if (s.charAt(i) != c) throw new IllegalStateException("Expected '" + c + "' at position " + i);
            i++;
        }
        private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
    }
}
