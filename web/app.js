/* Playlist Hub - front end. The playlist itself lives in the Java server (PlaylistLinked - a doubly linked list). */
const $ = s => document.querySelector(s);
const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const fmt = t => { t = Math.max(0, Math.floor(t || 0)); return Math.floor(t / 60) + ':' + String(t % 60).padStart(2, '0'); };
const hash = str => { let h = 5381; for (const c of str) h = ((h << 5) + h + c.charCodeAt(0)) >>> 0; return h; };
const hueOf = s => hash(s.title + s.artist) % 360;

/* ------------------------------------------------------------ state */
let songs = [];            // full playlist, in the same order as the Java linked list, head to tail
let view = 'all';          // 'all' | 'fav' | a genre name
let query = '';
let current = -1;          // id of the song that is loaded in the player
let playing = false, shuffleOn = false, repeatMode = 0;   // 0 off, 1 all, 2 one
let volume = 0.7, muted = false, seeking = false;
const files = new Map();   // song id -> object URL of a user-chosen audio file

/* Device songs are also kept in the browser's own storage (IndexedDB) so they still play after a refresh. */
const store = {
  db: null,
  open() {
    return new Promise(res => {
      try {
        const rq = indexedDB.open('playlisthub', 1);
        rq.onupgradeneeded = () => rq.result.createObjectStore('audio');
        rq.onsuccess = () => { this.db = rq.result; res(this.db); };
        rq.onerror = () => res(null);
      } catch (e) { res(null); }
    });
  },
  async put(id, rec) { const db = this.db || await this.open(); if (!db) return; try { db.transaction('audio', 'readwrite').objectStore('audio').put(rec, id); } catch (e) {} },
  async del(id) { const db = this.db || await this.open(); if (!db) return; try { db.transaction('audio', 'readwrite').objectStore('audio').delete(id); } catch (e) {} },
  async all() {
    const db = this.db || await this.open(); if (!db) return [];
    return new Promise(res => {
      const out = [];
      try {
        const rq = db.transaction('audio').objectStore('audio').openCursor();
        rq.onsuccess = () => { const c = rq.result; if (c) { out.push([c.key, c.value]); c.continue(); } else res(out); };
        rq.onerror = () => res(out);
      } catch (e) { res(out); }
    });
  }
};
const keepFile = (song, file) => store.put(song.id, { file, title: song.title });
async function restoreFiles() {
  for (const [id, rec] of await store.all()) {
    const s = byId(id);
    if (s && s.title === rec.title) { if (!files.has(id)) files.set(id, URL.createObjectURL(rec.file)); }
    else store.del(id);                              // the song is gone (or the playlist was replaced)
  }
  render();
}

/* ------------------------------------------------------------ server calls */
async function api(path, opts) {
  const r = await fetch('/api' + path, opts);
  return r.json();
}
const post = (path, data) => api(path, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: new URLSearchParams(data || {}) });
async function reload() { songs = await api('/songs'); render(); }

/* ------------------------------------------------------------ audio engine */
const audioEl = new Audio();
const directEl = new Audio();   // fallback: plays an online preview straight from its website (no visualizer)
let ctx, master, analyser;
function initAudio() {
  if (ctx) return;
  ctx = new (window.AudioContext || window.webkitAudioContext)();
  master = ctx.createGain();
  analyser = ctx.createAnalyser(); analyser.fftSize = 128;
  master.connect(analyser); analyser.connect(ctx.destination);
  ctx.createMediaElementSource(audioEl).connect(master);
  applyVolume();
}
function applyVolume() { if (master) master.gain.value = muted ? 0 : volume; directEl.volume = muted ? 0 : volume; }

/* Generated music: deterministic notes from the song's name, so a song always sounds the same */
const SCALE = [0, 2, 4, 7, 9, 12, 14, 16];
const synth = { song: null, offset: 0, startCtx: 0, lastStep: -1, timer: null, running: false, stepDur: .4, seed: 0, base: 48, bus: null };
function rnd(n) { let x = Math.imul(n | 0, 2654435761) >>> 0; x ^= x >>> 15; x = Math.imul(x, 2246822519) >>> 0; x ^= x >>> 13; return (x >>> 0) / 4294967296; }
function tone(midi, t, d, type, vol) {
  const o = ctx.createOscillator(), g = ctx.createGain();
  o.type = type; o.frequency.value = 440 * Math.pow(2, (midi - 69) / 12);
  g.gain.setValueAtTime(0.0001, t); g.gain.linearRampToValueAtTime(vol, t + 0.02); g.gain.exponentialRampToValueAtTime(0.0001, t + d);
  o.connect(g); g.connect(synth.bus); o.start(t); o.stop(t + d + 0.05);
}
function kick(t) {
  const o = ctx.createOscillator(), g = ctx.createGain();
  o.frequency.setValueAtTime(150, t); o.frequency.exponentialRampToValueAtTime(40, t + 0.15);
  g.gain.setValueAtTime(0.5, t); g.gain.exponentialRampToValueAtTime(0.0001, t + 0.2);
  o.connect(g); g.connect(synth.bus); o.start(t); o.stop(t + 0.22);
}
function playStep(k, t) {
  const sd = synth.stepDur, base = synth.base, s = synth.seed;
  if (rnd(s + k) > 0.22) tone(base + 24 + SCALE[Math.floor(rnd(s + k * 7 + 1) * SCALE.length)], t, sd * 1.8, 'triangle', 0.16);
  if (k % 8 === 0) tone(base - 12 + [0, 5, 7, 3][((k / 8) | 0) % 4], t, sd * 7, 'sine', 0.32);
  if (k % 4 === 0) kick(t);
  if (k % 2 === 1) tone(base + 36, t, sd * 0.3, 'square', 0.025);
}
function synthLoad(song) {
  synthPause(); synth.song = song; synth.offset = 0;
  const h = hash(song.title + song.artist);
  synth.seed = h; synth.base = 40 + (h % 12); synth.stepDur = 60 / (84 + (h % 50)) / 2;
}
function synthPos() { return synth.running ? synth.offset + (ctx.currentTime - synth.startCtx) : synth.offset; }
function synthStart() {
  synth.bus = ctx.createGain(); synth.bus.connect(master);
  synth.startCtx = ctx.currentTime + 0.05;
  synth.lastStep = Math.floor(synth.offset / synth.stepDur) - 1;
  synth.running = true;
  clearInterval(synth.timer); synth.timer = setInterval(synthTick, 80); synthTick();
}
function synthTick() {
  const pos = synthPos();
  if (pos >= synth.song.duration) { synthPause(); synth.offset = 0; onEnded(); return; }
  while ((synth.lastStep + 1) * synth.stepDur < pos + 0.25) {
    const k = ++synth.lastStep;
    const t = synth.startCtx + (k * synth.stepDur - synth.offset);
    if (t >= ctx.currentTime - 0.02) playStep(k, Math.max(t, ctx.currentTime));
  }
}
function synthPause() {
  if (!synth.running) return;
  synth.offset = Math.min(synthPos(), synth.song.duration);
  synth.running = false; clearInterval(synth.timer);
  if (synth.bus) { synth.bus.disconnect(); synth.bus = null; }
}

/* One small interface for both kinds of sound */
const player = {
  kind: 'synth',
  load(song) {
    this.stop();
    if (files.has(song.id)) { this.kind = 'file'; audioEl.src = files.get(song.id); }
    else if (song.previewUrl) { this.kind = 'file'; audioEl.src = streamUrl(song.previewUrl); }   // found online
    else { this.kind = 'synth'; if (ctx) synthLoad(song); else synth.song = song; }
  },
  async play(song) {
    initAudio(); await ctx.resume();
    if (this.kind === 'direct') await directEl.play();
    else if (this.kind === 'file') await audioEl.play();
    else { if (!synth.stepDur || synth.song !== song) synthLoad(song); synthStart(); }
  },
  pause() { if (this.kind === 'direct') directEl.pause(); else if (this.kind === 'file') audioEl.pause(); else synthPause(); },
  stop() { audioEl.pause(); directEl.pause(); synthPause(); },
  seek(t) {
    if (this.kind === 'direct') directEl.currentTime = t;
    else if (this.kind === 'file') audioEl.currentTime = t;
    else { const was = synth.running; synthPause(); synth.offset = t; if (was) synthStart(); }
  },
  get time() { return this.kind === 'direct' ? directEl.currentTime : this.kind === 'file' ? audioEl.currentTime : (synth.song && ctx ? synthPos() : synth.offset); },
  get duration() {
    const s = byId(current);
    if (this.kind === 'direct' && isFinite(directEl.duration)) return directEl.duration;
    if (this.kind === 'file' && isFinite(audioEl.duration)) return audioEl.duration;
    return s ? s.duration : 0;
  }
};
audioEl.onended = () => onEnded();
directEl.onended = () => onEnded();
audioEl.onerror = () => streamFailed();

/* An online song could not be streamed through the Java server: find out why, then try the preview link directly. */
async function streamFailed() {
  const s = byId(current);
  if (!s || !s.previewUrl || files.has(s.id) || player.kind !== 'file') { toast('Could not play that file'); setPlaying(false); return; }
  let why = '';
  try {
    const r = await fetch(streamUrl(s.previewUrl), { headers: { Range: 'bytes=0-1' } });
    if (!r.ok) why = (await r.json()).error || ('server answered ' + r.status);
  } catch (e) { why = 'the Java server did not answer'; }
  if (current !== s.id) return;                      // the person already picked another song
  player.kind = 'direct'; directEl.src = s.previewUrl;
  try {
    await directEl.play(); setPlaying(true); updateNowPlaying(); render();
    toast('Playing the preview directly (no visualizer)', 3500);
  } catch (e) {
    setPlaying(false); render();
    toast('Could not play: ' + (why || 'your network blocked the preview'), 8000);
  }
}

/* ------------------------------------------------------------ playback logic */
const byId = id => songs.find(s => s.id === id);
function visible() {
  return songs.filter(s => {
    const okView = view === 'all' || (view === 'fav' ? s.favorite : s.genre === view);
    const hay = (s.title + ' ' + s.artist + ' ' + s.genre).toLowerCase();
    return okView && hay.includes(query.toLowerCase());
  });
}
async function playSong(id) {
  const s = byId(id); if (!s) return;
  current = id; player.load(s);
  try { await player.play(s); setPlaying(true); } catch (e) { setPlaying(false); toast('Tap play to start audio'); }
  updateNowPlaying(); render();
}
function togglePlay() {
  if (current === -1) { const v = visible(); if (v.length) playSong(v[0].id); else toast('Add a song first'); return; }
  if (playing) { player.pause(); setPlaying(false); }
  else player.play(byId(current)).then(() => setPlaying(true));
  render();
}
function setPlaying(p) {
  playing = p;
  $('#playBtn').innerHTML = p ? '&#10074;&#10074;' : '&#9654;';
  $('#cover').classList.toggle('spin', p);
}
function step(dir, auto) {
  const list = visible(); if (!list.length) return;
  const i = list.findIndex(s => s.id === current);
  let n;
  if (shuffleOn && list.length > 1 && dir > 0) { do { n = Math.floor(Math.random() * list.length); } while (n === i); }
  else {
    n = i + dir;
    if (n >= list.length) { if (repeatMode === 1 || !auto) n = 0; else { player.stop(); setPlaying(false); render(); return; } }
    if (n < 0) n = list.length - 1;
  }
  playSong(list[n].id);
}
function onEnded() {
  if (repeatMode === 2) { player.seek(0); player.play(byId(current)); return; }
  step(1, true);
}

/* ------------------------------------------------------------ rendering */
function updateNowPlaying() {
  const s = byId(current);
  if (!s) {
    $('#npTitle').textContent = 'Pick a song to start'; $('#npArtist').textContent = 'Click any song in the playlist';
    $('#coverLetter').textContent = '\u266B'; $('#tDur').textContent = '0:00';
    $('#cover').classList.remove('art'); $('#cover').style.backgroundImage = ''; return;
  }
  const h = hueOf(s);
  document.documentElement.style.setProperty('--hue', h);
  $('#npTitle').textContent = s.title; $('#npArtist').textContent = s.artist + ' \u00B7 ' + s.genre;
  $('#coverLetter').textContent = s.artwork ? '' : s.title.charAt(0).toUpperCase();
  $('#cover').classList.toggle('art', !!s.artwork);
  $('#cover').style.backgroundImage = s.artwork ? `url("${s.artwork}")` : '';
  $('#tDur').textContent = fmt(s.duration); document.title = (playing ? '\u25B6 ' : '') + s.title + ' - Playlist Hub';
}
function renderChips() {
  const genres = [...new Set(songs.map(s => s.genre))].sort();
  const chips = [['all', 'All'], ['fav', '\u2665 Favorites'], ...genres.map(g => [g, g])];
  $('#chips').innerHTML = chips.map(([k, label]) => `<button class="chip ${view === k ? 'on' : ''}" data-view="${esc(k)}">${esc(label)}</button>`).join('');
}
function render() {
  renderChips();
  const list = visible();
  const total = songs.reduce((a, s) => a + s.duration, 0), favs = songs.filter(s => s.favorite).length;
  $('#stats').textContent = `${songs.length} songs \u00B7 ${fmt(total)} total \u00B7 ${favs} favorite${favs === 1 ? '' : 's'}` + (list.length !== songs.length ? ` \u00B7 showing ${list.length}` : '');
  $('#empty').hidden = list.length > 0;
  if (!list.length) $('#empty').innerHTML = query.trim().length > 1
    ? `No songs match \u201C${esc(query.trim())}\u201D in your playlist.<br><a id="emptyDevice">&#128193; Search my device</a> &nbsp;&middot;&nbsp; <a id="emptyOnline">&#127760; Search online</a>`
    : 'No songs match. Try another search or add one!';
  $('#songList').innerHTML = list.map(s => {
    const pos = songs.indexOf(s), active = s.id === current;
    return `<li class="row ${active ? 'active' : ''}" draggable="true" data-id="${s.id}" style="animation-delay:${Math.min(pos, 12) * 25}ms">
      <span class="grip" title="Drag to reorder">&#8942;&#8942;</span>
      <span class="idx">${active ? `<span class="eq ${playing ? '' : 'paused'}"><i></i><i></i><i></i></span>` : pos + 1}</span>
      <div class="mini ${s.artwork ? 'art' : ''}" style="--h:${hueOf(s)};${s.artwork ? `background-image:url('${esc(s.artwork)}')` : ''}">${s.artwork ? '' : esc(s.title.charAt(0).toUpperCase())}</div>
      <div class="meta"><b>${esc(s.title)}</b><small>${esc(s.artist)} &middot; ${esc(s.genre)}${files.has(s.id) ? ' &middot; &#127911; file' : s.previewUrl ? ' &middot; &#127760; online' : ''}</small></div>
      <span class="dur">${fmt(s.duration)}</span>
      <button class="act fav ${s.favorite ? 'on' : ''}" data-act="fav" title="Favorite">&#9829;</button>
      <button class="act ins" data-act="ins" title="Insert a new song after this one">&#10133;</button>
      <button class="act del" data-act="del" title="Remove">&#10005;</button></li>`;
  }).join('');
}

/* ------------------------------------------------------------ progress + visualizer */
const cv = $('#viz'), g2 = cv.getContext('2d'), BARS = 40, bars = new Array(BARS).fill(0);
function setPct(el, pct) { el.style.setProperty('--pct', pct + '%'); }
function frame() {
  requestAnimationFrame(frame);
  const data = new Uint8Array(analyser ? analyser.frequencyBinCount : 0);
  if (analyser && playing) analyser.getByteFrequencyData(data);
  g2.clearRect(0, 0, cv.width, cv.height);
  const w = cv.width / BARS, hue = getComputedStyle(document.documentElement).getPropertyValue('--hue');
  for (let i = 0; i < BARS; i++) {
    const target = playing && data.length ? (data[Math.floor(i * data.length / BARS * 0.75)] / 255) : 0.04;
    bars[i] += (target - bars[i]) * 0.25;
    const h = Math.max(3, bars[i] * cv.height);
    g2.fillStyle = `hsl(${(+hue + i * 3) % 360} 85% ${55 + bars[i] * 15}%)`;
    g2.beginPath(); g2.roundRect(i * w + 2, cv.height - h, w - 4, h, 3); g2.fill();
  }
  if (current !== -1 && !seeking) {
    const d = player.duration || 1, t = player.time;
    $('#seek').value = Math.min(1000, (t / d) * 1000); setPct($('#seek'), Math.min(100, (t / d) * 100));
    $('#tCur').textContent = fmt(t); $('#tDur').textContent = fmt(d);
  }
}

/* ------------------------------------------------------------ add-song dialog */
const dlg = $('#dlg');
function parseDur(str) {
  str = str.trim(); if (!str) return 180;
  if (str.includes(':')) { const [m, s] = str.split(':'); return (+m || 0) * 60 + (+s || 0); }
  return (+str || 0) * 60;
}
let afterId = -1;
function openAdd(after) {
  $('#addForm').reset(); $('#fDur').value = '3:00'; afterId = after;
  $('#optAfter').hidden = after < 0;
  $('#dlgTitle').textContent = after < 0 ? 'Add a song' : 'Insert after "' + byId(after).title + '"';
  if (after >= 0) $('#fWhere').value = 'after';
  $('#fPos').disabled = $('#fWhere').value !== 'position';
  $('#fPos').max = songs.length + 1;
  dlg.showModal(); $('#fTitle').focus();
}
$('#fWhere').onchange = () => { $('#fPos').disabled = $('#fWhere').value !== 'position'; };
$('#cancelBtn').onclick = () => dlg.close();
$('#fFile').onchange = e => {
  const f = e.target.files[0]; if (!f) return;
  if (!$('#fTitle').value) $('#fTitle').value = f.name.replace(/\.[^.]+$/, '');
  const probe = new Audio(URL.createObjectURL(f));
  probe.onloadedmetadata = () => { if (isFinite(probe.duration)) $('#fDur').value = fmt(probe.duration); };
};
$('#addForm').onsubmit = async e => {
  e.preventDefault();
  const f = $('#fFile').files[0];
  const res = await post('/songs', { title: $('#fTitle').value, artist: $('#fArtist').value, genre: $('#fGenre').value, duration: parseDur($('#fDur').value),
    where: $('#fWhere').value, position: Math.max(1, +$('#fPos').value || 1) - 1, afterId });
  if (!res.ok) { toast(res.error || 'Could not add song'); return; }
  if (f) { files.set(res.song.id, URL.createObjectURL(f)); keepFile(res.song, f); }
  dlg.close(); await reload(); toast('Added "' + res.song.title + '"');
  $('#songList').querySelector(`[data-id="${res.song.id}"]`)?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
};

/* ------------------------------------------------------------ online search (iTunes, through the Java server) */
const onlineDlg = $('#onlineDlg'), previewEl = new Audio();
let onlineResults = [], previewIdx = -1, devPreviewIdx = -1;
const streamUrl = u => '/api/stream?url=' + encodeURIComponent(u);
const inPlaylist = r => songs.some(s => s.title.toLowerCase() === r.title.slice(0, 80).toLowerCase() && s.artist.toLowerCase() === r.artist.slice(0, 60).toLowerCase());
function renderOnline() {
  $('#oResults').innerHTML = onlineResults.map((r, i) => {
    const added = inPlaylist(r), on = previewIdx === i;
    return `<li class="orow" data-i="${i}">
      ${r.artwork ? `<img src="${esc(r.artwork)}" alt="" loading="lazy">` : '<div class="mini">&#9835;</div>'}
      <div class="meta"><b>${esc(r.title)}</b><small>${[r.artist, r.genre, r.album].filter(Boolean).map(esc).join(' &middot; ')}</small></div>
      <span class="dur">${fmt(r.duration)}</span>
      <button class="obtn ${on ? 'on' : ''}" data-act="prev" title="Play a 30-second preview">${on ? '&#10074;&#10074;' : '&#9654;'}</button>
      <button class="btn ${added ? 'ghost' : 'primary'}" data-act="add" ${added ? 'disabled' : ''}>${added ? '&#10003; Added' : '+ Add'}</button></li>`;
  }).join('');
}
function stopPreview() { previewEl.pause(); if (previewIdx !== -1) { previewIdx = -1; renderOnline(); } if (devPreviewIdx !== -1) { devPreviewIdx = -1; renderDevice(); } }
async function onlineSearch(q) {
  stopPreview();
  $('#oStatus').textContent = 'Searching...'; $('#oResults').innerHTML = '';
  try {
    const res = await api('/online?q=' + encodeURIComponent(q));
    if (!Array.isArray(res)) throw new Error(res.error || 'Search failed');
    onlineResults = res;
    $('#oStatus').textContent = res.length ? res.length + ' songs found' : 'No songs found. Try different words.';
    renderOnline();
  } catch (e) {
    onlineResults = [];
    $('#oStatus').textContent = (e instanceof SyntaxError || e instanceof TypeError) ? 'Could not search. Is the Java server still running?' : e.message;
  }
}
function openOnline(q) {
  onlineDlg.showModal(); $('#oQuery').focus();
  if (q) { $('#oQuery').value = q; onlineSearch(q); } else renderOnline();
}
$('#onlineBtn').onclick = () => openOnline($('#search').value.trim().length > 1 ? $('#search').value.trim() : '');
$('#onlineForm').onsubmit = e => { e.preventDefault(); const q = $('#oQuery').value.trim(); if (q.length > 1) onlineSearch(q); };
$('#oClose').onclick = () => onlineDlg.close();
onlineDlg.addEventListener('close', stopPreview);
previewEl.onended = stopPreview;
previewEl.onerror = () => { if (previewIdx !== -1 || devPreviewIdx !== -1) { toast('Could not play that preview'); stopPreview(); } };
$('#empty').addEventListener('click', e => { if (e.target.id === 'emptyOnline') openOnline(query.trim()); else if (e.target.id === 'emptyDevice') openDevice(query.trim()); });
$('#oResults').addEventListener('click', async e => {
  const btn = e.target.closest('[data-act]'); if (!btn) return;
  const i = +btn.closest('.orow').dataset.i, r = onlineResults[i];
  if (btn.dataset.act === 'prev') {
    if (previewIdx === i) { stopPreview(); return; }
    if (playing) { player.pause(); setPlaying(false); render(); }       // only one thing plays at a time
    previewEl.src = streamUrl(r.previewUrl); previewIdx = i; renderOnline();
    previewEl.play().catch(() => { toast('Could not play that preview'); stopPreview(); });
  } else if (btn.dataset.act === 'add') {
    btn.disabled = true;
    const res = await post('/songs', { title: r.title, artist: r.artist, genre: r.genre, duration: r.duration, where: 'end', previewUrl: r.previewUrl, artwork: r.artwork });
    if (!res.ok) { toast(res.error || 'Could not add song'); btn.disabled = false; return; }
    await reload(); renderOnline(); toast('Added "' + res.song.title + '"');
  }
});

/* ------------------------------------------------------------ search my device (songs you pick from your own files) */
const deviceDlg = $('#deviceDlg');
let deviceFiles = [];
const previewUrls = new WeakMap();
const isAudio = f => f.type.startsWith('audio/') || /\.(mp3|m4a|aac|wav|ogg|oga|opus|flac|wma|weba)$/i.test(f.name);
const fileKey = f => (f.webkitRelativePath || f.name) + '|' + f.size + '|' + f.lastModified;
const previewUrlOf = f => { let u = previewUrls.get(f); if (!u) { u = URL.createObjectURL(f); previewUrls.set(f, u); } return u; };
function parseName(f) {                       // "01 - Artist - Title.mp3"  ->  { artist, title }
  let n = f.name.replace(/\.[^.]+$/, '').replace(/_/g, ' ').trim().replace(/^\d{1,3}\s*[.\-)]\s*/, '');
  const m = n.match(/^(.+?)\s+-\s+(.+)$/);
  return m ? { artist: m[1].trim(), title: m[2].trim() } : { artist: '', title: n || f.name };
}
const deviceAdded = f => { const p = parseName(f); return songs.some(s => files.has(s.id) && s.title.toLowerCase() === p.title.slice(0, 80).toLowerCase()); };
function probeDuration(url) {
  return new Promise(res => {
    const a = new Audio(url); let done = false;
    const end = v => { if (!done) { done = true; res(v); } };
    a.onloadedmetadata = () => end(isFinite(a.duration) ? Math.round(a.duration) : 180);
    a.onerror = () => end(180);
    setTimeout(() => end(180), 4000);
  });
}
function renderDevice() {
  const q = $('#dQuery').value.trim().toLowerCase();
  const matches = [];
  deviceFiles.forEach((f, i) => { if (!q || (f.webkitRelativePath || f.name).toLowerCase().includes(q)) matches.push(i); });
  const shown = matches.slice(0, 100);
  $('#dStatus').textContent = !deviceFiles.length ? 'Choose music files or a folder to begin.'
    : `${deviceFiles.length} songs on this device \u00B7 ${matches.length} match${matches.length > 100 ? ' (showing the first 100, type to narrow it down)' : ''}`;
  $('#dResults').innerHTML = shown.map(i => {
    const f = deviceFiles[i], p = parseName(f), added = deviceAdded(f), on = devPreviewIdx === i;
    const hue = [...f.name].reduce((a, c) => a + c.charCodeAt(0), 0) % 360;
    const folder = f.webkitRelativePath ? f.webkitRelativePath.split('/').slice(0, -1).join('/') : '';
    return `<li class="orow" data-i="${i}">
      <div class="mini" style="--h:${hue}">&#9835;</div>
      <div class="meta"><b>${esc(p.title)}</b><small>${[p.artist, folder].filter(Boolean).map(esc).join(' &middot; ') || esc(f.name)}</small></div>
      <span class="dur">${(f.size / 1048576).toFixed(1)} MB</span>
      <button class="obtn ${on ? 'on' : ''}" data-act="prev" title="Play it here">${on ? '&#10074;&#10074;' : '&#9654;'}</button>
      <button class="btn ${added ? 'ghost' : 'primary'}" data-act="add" ${added ? 'disabled' : ''}>${added ? '&#10003; Added' : '+ Add'}</button></li>`;
  }).join('');
}
function addPicked(list) {
  const seen = new Set(deviceFiles.map(fileKey));
  for (const f of [...list]) if (isAudio(f) && !seen.has(fileKey(f))) { deviceFiles.push(f); seen.add(fileKey(f)); }
  deviceFiles.sort((a, b) => (a.webkitRelativePath || a.name).localeCompare(b.webkitRelativePath || b.name));
  renderDevice();
}
function openDevice(q) {
  deviceDlg.showModal();
  $('#dQuery').value = q || '';
  renderDevice();
  if (deviceFiles.length) $('#dQuery').focus();
}
if (!('webkitdirectory' in document.createElement('input'))) $('#dFolderLbl').hidden = true;   // phones that cannot pick folders
$('#deviceBtn').onclick = () => openDevice($('#search').value.trim().length > 1 ? $('#search').value.trim() : '');
$('#dFiles').onchange = e => { addPicked(e.target.files); e.target.value = ''; };
$('#dFolder').onchange = e => { addPicked(e.target.files); e.target.value = ''; };
$('#deviceForm').onsubmit = e => { e.preventDefault(); renderDevice(); };
$('#dQuery').oninput = renderDevice;
$('#dClose').onclick = () => deviceDlg.close();
deviceDlg.addEventListener('close', stopPreview);
$('#dResults').addEventListener('click', async e => {
  const btn = e.target.closest('[data-act]'); if (!btn) return;
  const i = +btn.closest('.orow').dataset.i, f = deviceFiles[i];
  if (btn.dataset.act === 'prev') {
    if (devPreviewIdx === i) { stopPreview(); return; }
    if (playing) { player.pause(); setPlaying(false); render(); }
    previewEl.src = previewUrlOf(f); devPreviewIdx = i; renderDevice();
    previewEl.play().catch(() => { toast('Could not play that file'); stopPreview(); });
  } else if (btn.dataset.act === 'add') {
    btn.disabled = true;
    const p = parseName(f), url = URL.createObjectURL(f);
    const res = await post('/songs', { title: p.title, artist: p.artist, genre: '', duration: await probeDuration(url), where: 'end' });
    if (!res.ok) { URL.revokeObjectURL(url); toast(res.error || 'Could not add song'); btn.disabled = false; return; }
    files.set(res.song.id, url); keepFile(res.song, f);
    await reload(); renderDevice(); toast('Added "' + res.song.title + '"');
  }
});

/* ------------------------------------------------------------ events */
$('#songList').addEventListener('click', async e => {
  const row = e.target.closest('.row'); if (!row) return;
  const id = +row.dataset.id, act = e.target.closest('[data-act]')?.dataset.act;
  if (act === 'fav') { await post(`/songs/${id}/favorite`); const s = byId(id); s.favorite = !s.favorite; render(); toast(s.favorite ? 'Added to favorites' : 'Removed from favorites'); }
  else if (act === 'ins') openAdd(id);
  else if (act === 'del') {
    const s = byId(id);
    if (id === current) { player.stop(); setPlaying(false); current = -1; updateNowPlaying(); }
    if (files.has(id)) { URL.revokeObjectURL(files.get(id)); files.delete(id); }
    store.del(id);
    await api('/songs/' + id, { method: 'DELETE' }); await reload(); toast('Removed "' + s.title + '"');
  } else if (id === current) togglePlay();
  else playSong(id);
});
$('#chips').addEventListener('click', e => { const b = e.target.closest('.chip'); if (b) { view = b.dataset.view; render(); } });
$('#search').addEventListener('input', e => { query = e.target.value; render(); });

// drag and drop re-ordering -> Java re-links the node inside the list
let dragId = null;
const list = $('#songList');
list.addEventListener('dragstart', e => { const r = e.target.closest('.row'); if (!r) return; dragId = +r.dataset.id; r.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; e.dataTransfer.setData('text/plain', dragId); });
list.addEventListener('dragend', () => { dragId = null; document.querySelectorAll('.row').forEach(r => r.classList.remove('dragging', 'over')); });
list.addEventListener('dragover', e => { e.preventDefault(); document.querySelectorAll('.row.over').forEach(r => r.classList.remove('over')); e.target.closest('.row')?.classList.add('over'); });
list.addEventListener('drop', async e => {
  e.preventDefault(); const r = e.target.closest('.row'); if (!r || dragId === null) return;
  if (view !== 'all' || query) { toast('Clear the search/filter to reorder'); return; }
  const from = songs.findIndex(s => s.id === dragId), to = songs.findIndex(s => s.id === +r.dataset.id);
  if (from !== to) { await post('/move', { from, to }); await reload(); }
});

$('#playBtn').onclick = togglePlay;
$('#nextBtn').onclick = () => step(1, false);
$('#prevBtn').onclick = () => { if (player.time > 3) player.seek(0); else step(-1, false); };
$('#shuffleBtn').onclick = () => { shuffleOn = !shuffleOn; $('#shuffleBtn').classList.toggle('on', shuffleOn); toast('Shuffle play ' + (shuffleOn ? 'on' : 'off')); };
$('#repeatBtn').onclick = () => {
  repeatMode = (repeatMode + 1) % 3;
  $('#repeatBtn').classList.toggle('on', repeatMode > 0);
  $('#repeatBtn').innerHTML = repeatMode === 2 ? '&#128258;' : '&#128257;';
  toast(['Repeat off', 'Repeat playlist', 'Repeat one song'][repeatMode]);
};
const seekEl = $('#seek');
seekEl.addEventListener('input', () => { seeking = true; setPct(seekEl, seekEl.value / 10); $('#tCur').textContent = fmt(seekEl.value / 1000 * player.duration); });
seekEl.addEventListener('change', () => { if (current !== -1) player.seek(seekEl.value / 1000 * player.duration); seeking = false; });
const volEl = $('#vol');
function setVol(v) { volume = Math.max(0, Math.min(1, v)); muted = volume === 0; volEl.value = volume * 100; setPct(volEl, volume * 100); applyVolume(); $('#muteBtn').innerHTML = muted ? '&#128263;' : '&#128266;'; }
volEl.addEventListener('input', () => setVol(volEl.value / 100));
$('#muteBtn').onclick = () => { muted = !muted; applyVolume(); $('#muteBtn').innerHTML = muted ? '&#128263;' : '&#128266;'; };

document.addEventListener('keydown', e => {
  if (e.target.matches('input, textarea') ) { if (e.key === 'Escape') e.target.blur(); return; }
  if (dlg.open || onlineDlg.open || deviceDlg.open) return;
  const k = e.key;
  if (k === ' ') { e.preventDefault(); togglePlay(); }
  else if (k === 'ArrowRight') step(1, false);
  else if (k === 'ArrowLeft') step(-1, false);
  else if (k === 'ArrowUp') { e.preventDefault(); setVol(volume + 0.05); }
  else if (k === 'ArrowDown') { e.preventDefault(); setVol(volume - 0.05); }
  else if (k.toLowerCase() === 's') $('#shuffleBtn').click();
  else if (k.toLowerCase() === 'r') $('#repeatBtn').click();
  else if (k.toLowerCase() === 'm') $('#muteBtn').click();
  else if (k === '/') { e.preventDefault(); $('#search').focus(); }
});

let toastTimer;
function toast(msg, ms = 1800) { const t = $('#toast'); t.textContent = msg; t.classList.add('show'); clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.remove('show'), ms); }

/* ------------------------------------------------------------ start */
const fitTop = () => document.documentElement.style.setProperty('--topH', document.querySelector('.top').offsetHeight + 'px');
addEventListener('resize', fitTop); fitTop();
setVol(0.7);
reload().then(restoreFiles);
frame();
