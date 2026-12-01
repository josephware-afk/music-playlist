# Playlist Hub - Java Music Playlist Web App (Doubly Linked List version)

## How to run
1. Install JDK 11 or newer (check with:  javac -version).
2. Open a terminal inside this folder.
3. Windows: double-click run.bat (or run it in the terminal).
   Mac/Linux: ./run.sh
   Or manually:  javac -d out src/*.java   then   java -cp out Main
4. Open http://localhost:8080 in your browser. (Another port: java -cp out Main 9090)

## How it works
- Java (src/): a small web server (com.sun.net.httpserver, no libraries needed).
  - Song.java          - a song (id, title, artist, genre, duration, favorite)
  - PlaylistLinked.java - the playlist stored in a DOUBLY LINKED LIST (head, tail, size,
                         nodes with prev/next): add first/last/at position/after a song,
                         remove first/last/by id, move, reverse, sort, shuffle, search, saving
  - OnlineSearch.java  - searches songs on the internet (iTunes Search API, no key needed)
  - Main.java          - serves web/ and the REST API (/api/songs, /api/move, /api/shuffle, /api/online ...)
- Web page (web/): HTML + CSS + JavaScript user interface that talks to the Java API.

## Two ways to search for new songs
- **Search my device** - pick music files or a whole folder, then filter them by name. Press play to hear a song,
  **+ Add** to put it in the playlist. Added songs are remembered by the browser, so they still play after a refresh.
  (A web page cannot scan your whole disk by itself, so you choose the files or folder first. Nothing is uploaded.)
- **Search online** - see below.
The box at the top still filters the songs already in your playlist; if nothing matches, links offer both searches.

The page fits any screen: laptop, tablet, phone and big monitors (the layout and buttons rearrange themselves).

## Online song search
Click **Find online** (or search in the box, then click "Search online for ...") and type a song, artist
or album. Results come from the iTunes catalogue through the Java server:
- GET /api/online?q=burna+boy  -> up to 20 songs (title, artist, album, genre, length, cover, preview link)
- GET /api/stream?url=...      -> plays the 30-second preview through your server (only Apple hosts allowed)
Press the play button on a result to hear the preview, and **+ Add** to put it at the end of your playlist.
Added songs keep their cover image and preview link (saved as extra columns in playlist.tsv), so they
still play after a refresh. Needs an internet connection. It tries iTunes first and falls back to Deezer if iTunes is blocked on your network (Deezer results have no genre). Online songs play a 30-second preview, not the full song.

## Features
Play / pause / next / previous, seek bar, volume, mute, shuffle play, repeat (off/all/one),
live audio visualizer, spinning disc cover, colour theme that changes per song,
search, genre + favorites filters, add / remove songs, favorites hearts,
drag-and-drop re-ordering, "Shuffle order" button, keyboard shortcuts,
and optional upload of your own audio files (played in the browser).

Songs without a file play a generated tune so everything can be tested offline.
The playlist is saved in playlist.tsv next to the program.
Note: uploaded audio files are held by the browser only; after a page refresh the
song stays in the playlist but plays its generated tune until you add the file again.
