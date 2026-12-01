import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * PlaylistLinked.java - the playlist, stored in a DOUBLY LINKED LIST.
 *
 * Every song lives in a Node that points to the node before it (prev) and the
 * node after it (next). The list keeps a head (first song), a tail (last song)
 * and a size counter. There is no fixed capacity: adding a song just creates
 * one new node and re-links the pointers, nothing is copied or shifted.
 *
 * Operations: addFirst, addLast, insertAt, insertAfter, removeFirst, removeLast,
 * removeAt, removeById, move, reverse, sortByTitle, shuffle, search, traverse
 * forward and backward. The list is saved to a tab-separated file.
 * All public methods are synchronized because the web server handles several
 * requests at the same time.
 */
public class PlaylistLinked {

    /** One node of the list: a song plus two links. */
    private static class Node {
        Song song;
        Node prev, next;
        Node(Song song) { this.song = song; }
    }

    private Node head = null;     // first song
    private Node tail = null;     // last song
    private int size = 0;
    private int nextId = 1;
    private final Path file;
    private final Random random = new Random();

    public PlaylistLinked(Path file) {
        this.file = file;
        if (Files.exists(file)) {
            load();
        } else {
            seed();
            save();
        }
    }

    // ---------- core linked-list operations (private, no saving) ----------

    /** Insert at the beginning: O(1). */
    private void linkFirst(Song s) {
        Node n = new Node(s);
        n.next = head;
        if (head != null) head.prev = n; else tail = n;
        head = n;
        size++;
    }

    /** Insert at the end: O(1) thanks to the tail pointer. */
    private void linkLast(Song s) {
        Node n = new Node(s);
        n.prev = tail;
        if (tail != null) tail.next = n; else head = n;
        tail = n;
        size++;
    }

    /** Insert a new node right before an existing node 'succ'. */
    private void linkBefore(Song s, Node succ) {
        Node pred = succ.prev;
        Node n = new Node(s);
        n.prev = pred;
        n.next = succ;
        succ.prev = n;
        if (pred == null) head = n; else pred.next = n;
        size++;
    }

    /** Cut a node out of the list by re-pointing its neighbours: O(1) once found. */
    private void unlink(Node n) {
        if (n.prev == null) head = n.next; else n.prev.next = n.next;
        if (n.next == null) tail = n.prev; else n.next.prev = n.prev;
        n.prev = n.next = null;
        size--;
    }

    /** Walk to the node at a position. Starts from the nearer end (head or tail). */
    private Node nodeAt(int index) {
        if (index < 0 || index >= size) return null;
        Node cur;
        if (index < size / 2) {
            cur = head;
            for (int i = 0; i < index; i++) cur = cur.next;
        } else {
            cur = tail;
            for (int i = size - 1; i > index; i--) cur = cur.prev;
        }
        return cur;
    }

    private Node nodeById(int id) {          // linear search, O(n)
        for (Node cur = head; cur != null; cur = cur.next) if (cur.song.getId() == id) return cur;
        return null;
    }

    private int indexOfId(int id) {
        int i = 0;
        for (Node cur = head; cur != null; cur = cur.next, i++) if (cur.song.getId() == id) return i;
        return -1;
    }

    // ---------- operations used by the web API ----------

    /** where: "end" (default), "start", or "position" (0-based index). */
    public synchronized Song add(String title, String artist, String genre, int duration,
                                 String where, int position) {
        return add(title, artist, genre, duration, where, position, "", "");
    }

    /** Same, for a song found online (it keeps its preview link and cover image). */
    public synchronized Song add(String title, String artist, String genre, int duration,
                                 String where, int position, String previewUrl, String artwork) {
        Song s = new Song(nextId++, title, artist, genre, duration, false, previewUrl, artwork);
        if ("start".equals(where)) {
            linkFirst(s);
        } else if ("position".equals(where)) {
            if (position <= 0) linkFirst(s);
            else if (position >= size) linkLast(s);
            else linkBefore(s, nodeAt(position));
        } else {
            linkLast(s);
        }
        save();
        return s;
    }

    /** Insert a new song directly after the song with the given id. */
    public synchronized Song insertAfter(int afterId, String title, String artist, String genre, int duration) {
        return insertAfter(afterId, title, artist, genre, duration, "", "");
    }

    public synchronized Song insertAfter(int afterId, String title, String artist, String genre, int duration,
                                         String previewUrl, String artwork) {
        Node target = nodeById(afterId);
        if (target == null) return null;
        Song s = new Song(nextId++, title, artist, genre, duration, false, previewUrl, artwork);
        if (target.next == null) linkLast(s); else linkBefore(s, target.next);
        save();
        return s;
    }

    public synchronized boolean removeById(int id) {
        Node n = nodeById(id);
        if (n == null) return false;
        unlink(n);
        save();
        return true;
    }

    public synchronized boolean removeFirst() {
        if (head == null) return false;
        unlink(head);
        save();
        return true;
    }

    public synchronized boolean removeLast() {
        if (tail == null) return false;
        unlink(tail);
        save();
        return true;
    }

    public synchronized boolean removeAt(int index) {
        Node n = nodeAt(index);
        if (n == null) return false;
        unlink(n);
        save();
        return true;
    }

    public synchronized boolean toggleFavorite(int id) {
        Node n = nodeById(id);
        if (n == null) return false;
        n.song.toggleFavorite();
        save();
        return true;
    }

    /** Moves the song at position 'from' to position 'to' (drag and drop). */
    public synchronized boolean move(int from, int to) {
        if (from < 0 || to < 0 || from >= size || to >= size) return false;
        if (from == to) return true;
        Node n = nodeAt(from);
        Node dest = nodeAt(to);
        unlink(n);
        if (from < to) {                      // moving down: land after dest
            if (dest.next == null) linkLast(n.song); else linkBefore(n.song, dest.next);
        } else {                              // moving up: land before dest
            linkBefore(n.song, dest);
        }
        save();
        return true;
    }

    /** Reverse the list by swapping every node's prev and next pointers. */
    public synchronized void reverse() {
        Node cur = head;
        while (cur != null) {
            Node tmp = cur.next;
            cur.next = cur.prev;
            cur.prev = tmp;
            cur = tmp;                        // 'tmp' was the old next
        }
        Node t = head; head = tail; tail = t;
        save();
    }

    /** Insertion sort on the list by title (A to Z), stable. */
    public synchronized void sortByTitle() {
        List<Song> all = toSongList();
        all.sort((a, b) -> a.getTitle().compareToIgnoreCase(b.getTitle()));
        rebuild(all);
        save();
    }

    /** Fisher-Yates shuffle: nodes are copied to a temporary list, shuffled, and re-linked. */
    public synchronized void shuffle() {
        List<Song> all = toSongList();
        for (int i = all.size() - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            Song tmp = all.get(i); all.set(i, all.get(j)); all.set(j, tmp);
        }
        rebuild(all);
        save();
    }

    public synchronized void clear() {
        head = tail = null;
        size = 0;
        save();
    }

    /** Traverse forward (head to tail) and filter by search text. */
    public synchronized List<Song> list(String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        List<Song> out = new ArrayList<>();
        for (Node cur = head; cur != null; cur = cur.next) {
            Song s = cur.song;
            String hay = (s.getTitle() + " " + s.getArtist() + " " + s.getGenre()).toLowerCase();
            if (q.isEmpty() || hay.contains(q)) out.add(s);
        }
        return out;
    }

    /** Traverse backward (tail to head) - possible because the list is doubly linked. */
    public synchronized List<Song> listBackward() {
        List<Song> out = new ArrayList<>();
        for (Node cur = tail; cur != null; cur = cur.prev) out.add(cur.song);
        return out;
    }

    /** The song that comes after / before the given id, following the pointers. Null at the ends. */
    public synchronized Song neighbour(int id, boolean forward) {
        Node n = nodeById(id);
        if (n == null) return null;
        Node r = forward ? n.next : n.prev;
        return r == null ? null : r.song;
    }

    public synchronized int positionOf(int id) { return indexOfId(id); }

    public synchronized String statsJson() {
        int total = 0, favs = 0;
        for (Node cur = head; cur != null; cur = cur.next) {
            total += cur.song.getDuration();
            if (cur.song.isFavorite()) favs++;
        }
        String h = head == null ? "null" : "\"" + Song.esc(head.song.getTitle()) + "\"";
        String t = tail == null ? "null" : "\"" + Song.esc(tail.song.getTitle()) + "\"";
        return "{\"count\":" + size + ",\"totalSeconds\":" + total + ",\"favorites\":" + favs +
               ",\"head\":" + h + ",\"tail\":" + t + "}";
    }

    // ---------- helpers ----------

    private List<Song> toSongList() {
        List<Song> all = new ArrayList<>();
        for (Node cur = head; cur != null; cur = cur.next) all.add(cur.song);
        return all;
    }

    /** Throw away the old links and build a fresh chain in the given order. */
    private void rebuild(List<Song> order) {
        head = tail = null;
        size = 0;
        for (Song s : order) linkLast(s);
    }

    // ---------- saving / loading ----------

    private static String clean(String s) { return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '); }

    private void save() {
        List<String> lines = new ArrayList<>();
        for (Node cur = head; cur != null; cur = cur.next) {
            Song s = cur.song;
            lines.add(s.getId() + "\t" + clean(s.getTitle()) + "\t" + clean(s.getArtist()) + "\t" +
                      clean(s.getGenre()) + "\t" + s.getDuration() + "\t" + s.isFavorite() + "\t" +
                      clean(s.getPreviewUrl()) + "\t" + clean(s.getArtwork()));
        }
        try { Files.write(file, lines, StandardCharsets.UTF_8); }
        catch (IOException e) { System.err.println("Could not save playlist: " + e.getMessage()); }
    }

    private void load() {
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] p = line.split("\t", -1);
                if (p.length < 6) continue;
                int id = Integer.parseInt(p[0]);
                // columns 7 and 8 (preview link, cover image) are optional, so old playlist.tsv files still load
                linkLast(new Song(id, p[1], p[2], p[3], Integer.parseInt(p[4]), Boolean.parseBoolean(p[5]),
                                  p.length > 6 ? p[6] : "", p.length > 7 ? p[7] : ""));
                if (id >= nextId) nextId = id + 1;
            }
        } catch (IOException | NumberFormatException e) {
            System.err.println("Could not read playlist file: " + e.getMessage());
        }
    }

    private void seed() {
        String[][] demo = {
            {"Harmattan Breeze",     "Kofi Mensah",     "Highlife",  "212"},
            {"Golden Hour",          "Ama Serwaa",      "Afrobeats", "195"},
            {"Neon Rain",            "Circuit Fox",     "Synthwave", "230"},
            {"Late Night Coding",    "Lo-Fi Lab",       "Lo-fi",     "184"},
            {"Cape Coast Waves",     "Yaw Boateng",     "Chill",     "248"},
            {"Kente Dreams",         "Efua Quartet",    "Jazz",      "260"},
            {"Sunday Slow Jam",      "Nana Addo Trio",  "Soul",      "205"},
            {"Afterglow",            "Violet Static",   "Synthwave", "221"}
        };
        for (String[] d : demo) linkLast(new Song(nextId++, d[0], d[1], d[2], Integer.parseInt(d[3]), false));
    }
}
