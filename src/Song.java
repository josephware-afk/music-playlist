/**
 * Song.java - one song in the playlist (a simple data class).
 */
public class Song {
    private final int id;
    private String title;
    private String artist;
    private String genre;
    private int duration;        // seconds
    private boolean favorite;
    private final String previewUrl;   // online 30-second preview (empty for songs added by hand)
    private final String artwork;      // online cover image (empty for songs added by hand)

    public Song(int id, String title, String artist, String genre, int duration, boolean favorite) {
        this(id, title, artist, genre, duration, favorite, "", "");
    }

    public Song(int id, String title, String artist, String genre, int duration, boolean favorite,
                String previewUrl, String artwork) {
        this.id = id;
        this.title = title;
        this.artist = artist;
        this.genre = genre;
        this.duration = duration;
        this.favorite = favorite;
        this.previewUrl = previewUrl == null ? "" : previewUrl;
        this.artwork = artwork == null ? "" : artwork;
    }

    public int getId()          { return id; }
    public String getTitle()    { return title; }
    public String getArtist()   { return artist; }
    public String getGenre()    { return genre; }
    public int getDuration()    { return duration; }
    public boolean isFavorite() { return favorite; }
    public String getPreviewUrl() { return previewUrl; }
    public String getArtwork()    { return artwork; }

    public void toggleFavorite() { favorite = !favorite; }

    /** Escapes text so it can be placed safely inside a JSON string. */
    public static String esc(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                default:   sb.append(c);
            }
        }
        return sb.toString();
    }

    public String toJson() {
        return "{\"id\":" + id +
               ",\"title\":\"" + esc(title) + "\"" +
               ",\"artist\":\"" + esc(artist) + "\"" +
               ",\"genre\":\"" + esc(genre) + "\"" +
               ",\"duration\":" + duration +
               ",\"favorite\":" + favorite +
               ",\"previewUrl\":\"" + esc(previewUrl) + "\"" +
               ",\"artwork\":\"" + esc(artwork) + "\"" + "}";
    }
}
