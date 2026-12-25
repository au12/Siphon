#!/usr/bin/env python3
"""A fake Plex for Siphon's tests, screenshots and local development: plex.tv sign-in and resources plus a
Plex Media Server with two libraries, artwork, range-capable media and a Downloads queue that "converts".

    python3 mock/server.py [--port 32400] [--convert-seconds 8] [--pin-polls 2]

Every title is made up. With ffmpeg on the PATH it renders real (short) test videos into mock/media/ on first
start so the apps' playback checks can decode them; without it the files are placeholder bytes with the
right container signature, which is enough for the protocol tests.

Sign-in: the PIN is authorised after --pin-polls checks. The account token is "mock-token".
"""
import argparse, json, os, random, re, shutil, struct, subprocess, tempfile, threading, time, zlib
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

HERE = os.path.dirname(os.path.abspath(__file__))
MEDIA = os.path.join(HERE, "media")
TOKEN = "mock-token"
MACHINE = "mock-server-1"
NOW = 1766000000

# ---------------------------------------------------------------------------------------------- media files

FILES = {
    # name: (ffmpeg args, fallback magic, container, video, audio)
    "uhd.mkv": (["-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=24", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                 "-t", "30", "-c:v", "libx265", "-preset", "ultrafast", "-pix_fmt", "yuv420p10le",
                 "-x265-params", "log-level=error:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc",
                 "-c:a", "ac3", "-ac", "6", "-b:a", "384k"], b"\x1a\x45\xdf\xa3", "mkv"),
    "fhd.mkv": (["-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=24", "-f", "lavfi", "-i", "sine=frequency=330:sample_rate=48000",
                 "-t", "30", "-c:v", "libx264", "-preset", "veryfast", "-crf", "28", "-c:a", "aac", "-b:a", "192k"],
                b"\x1a\x45\xdf\xa3", "mkv"),
    "hd.mp4": (["-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=24", "-f", "lavfi", "-i", "sine=frequency=550:sample_rate=48000",
                "-t", "30", "-c:v", "libx264", "-preset", "veryfast", "-crf", "30", "-c:a", "aac", "-b:a", "128k",
                "-movflags", "+faststart"], b"\x00\x00\x00\x20ftypisom", "mp4"),
    # Long enough that a slow simulator doesn't reach the end while it's being tapped, and small.
    "long.mp4": (["-f", "lavfi", "-i", "testsrc=size=1280x720:rate=8", "-f", "lavfi", "-i", "sine=frequency=550:sample_rate=48000",
                  "-t", "300", "-c:v", "libx264", "-preset", "veryfast", "-crf", "36", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "48k",
                  "-movflags", "+faststart"], b"\x00\x00\x00\x20ftypisom", "mp4"),
    # Music (v0.3): short tones in three formats, so gapless playback and album downloads have something to play.
    "tone.m4a": (["-f", "lavfi", "-i", "sine=frequency=392:sample_rate=44100", "-t", "20", "-c:a", "aac", "-b:a", "160k",
                  "-movflags", "+faststart"], b"\x00\x00\x00\x20ftypM4A ", "mp4"),
    "tone.flac": (["-f", "lavfi", "-i", "sine=frequency=440:sample_rate=44100", "-t", "20", "-c:a", "flac"], b"fLaC", "flac"),
    "tone.mp3": (["-f", "lavfi", "-i", "sine=frequency=494:sample_rate=44100", "-t", "20", "-c:a", "libmp3lame", "-b:a", "192k"],
                 b"ID3\x04", "mp3"),
}


def ensure_media():
    os.makedirs(MEDIA, exist_ok=True)
    have_ffmpeg = shutil.which("ffmpeg") is not None
    for name, (args, magic, _container) in FILES.items():
        path = os.path.join(MEDIA, name)
        if os.path.exists(path) and os.path.getsize(path) > 0:
            continue
        ok = False
        if have_ffmpeg:
            ok = subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *args, path]).returncode == 0
        if not ok:
            rnd = random.Random(name)
            with open(path, "wb") as f:
                f.write(magic + bytes(rnd.getrandbits(8) for _ in range(2_000_000)))


def probe(name):
    """(bytes, duration ms) of a media file."""
    path = os.path.join(MEDIA, name)
    size = os.path.getsize(path)
    duration = 30000
    if shutil.which("ffprobe"):
        out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", path],
                             capture_output=True, text=True).stdout.strip()
        try:
            duration = int(float(out) * 1000)
        except ValueError:
            pass
    return size, duration

# ---------------------------------------------------------------------------------------------- catalogue

MOVIES = [
    ("The Quiet Meridian", 2026, "PG-13", "A lighthouse keeper's last season on an island the maps forgot.", "uhd.mkv", (21, 64, 47)),
    ("Paper Comets", 2024, "PG", "Two siblings build a rocket out of a junkyard and a summer.", "fhd.mkv", (138, 101, 40)),
    ("Low Tide Radio", 2025, "R", "A pirate DJ broadcasts the last night of a seaside town.", "hd.mp4", (58, 40, 90)),
    ("Brass Garden", 2023, "PG-13", "An inventor's automatons keep tending a garden after she is gone.", "fhd.mkv", (120, 84, 30)),
    ("Northbound", 2026, "PG-13", "Night trains, one suitcase and a promise to be home by morning.", "uhd.mkv", (25, 45, 80)),
    ("Field Notes", 2022, "G", "A year in a meadow, told by the creatures who live in it.", "long.mp4", (60, 98, 52)),
    ("The Long Exposure", 2025, "R", "A photographer finds the same stranger in every picture she took.", "fhd.mkv", (90, 30, 34)),
    ("Static Bloom", 2024, "PG-13", "A radio telescope picks up a song nobody wrote.", "uhd.mkv", (32, 70, 88)),
]

SHOWS = [
    ("Harbor Lights", 2025, "TV-14", "A small-town harbor and the people who keep it running.", (24, 58, 72), 2, 6),
    ("Kitchen Physics", 2024, "TV-PG", "A chef and a physicist settle arguments in the kitchen.", (130, 70, 36), 1, 8),
]

ARTISTS = [
    ("The Moorings", (40, 80, 96), [("Tide Tables", 2024, "tone.m4a"), ("Harbour Songs", 2021, "tone.flac")]),
    ("Paper Lanterns", (150, 90, 50), [("Night Market", 2025, "tone.mp3"), ("Slow Signals", 2023, "tone.m4a")]),
]
TRACKS = ["Morning Ferry", "Rope and Anchor", "Lamp Room", "Out Past the Buoys"]

LYRICS = ("[ti:Morning Ferry]\n[ar:The Moorings]\n[00:01.00]The ferry leaves at six\n[00:04.50]The gulls already know\n"
          "[00:08.00]Every face along the rail\n[00:11.50]Is someone going home\n[00:15.00]\n[00:16.00]Morning ferry, carry me\n")

KID_TOKEN = "mock-token-kid"
HOME_USERS = [
    {"id": 1, "uuid": "mockuser", "title": "Siphon Demo", "username": "siphon-demo", "thumb": "", "admin": True, "guest": False,
     "restricted": False, "protected": False, "home": True},
    {"id": 2, "uuid": "mockkid", "title": "Robin", "username": "", "thumb": "", "admin": False, "guest": False,
     "restricted": True, "protected": True, "home": True},
]
KID_PIN = "1234"


CHAPTERS = ["Opening", "The Letter", "Crossing", "Home"]


class Catalogue:
    def __init__(self):
        self.files = {name: probe(name) for name in FILES}
        self.items = {}     # ratingKey -> metadata dict
        self.children = {}  # ratingKey -> [ratingKey]
        self.sections = {"1": [], "2": [], "3": []}
        self.lyrics = {}      # stream id -> LRC text
        self.extra_subs = {}  # rating key -> [subtitle streams added by "subtitle search"]
        self.colors = {}
        self.part_files = {}  # part id -> media file name
        key = 1000
        for i, (title, year, rating, summary, fname, color) in enumerate(MOVIES):
            key += 1
            rk = str(key)
            self.items[rk] = self.playable(rk, "movie", title, year, rating, summary, fname, i)
            self.colors[rk] = color
            self.sections["1"].append(rk)
        for s, (title, year, rating, summary, color, seasons, episodes) in enumerate(SHOWS):
            key += 1
            show = str(key)
            self.colors[show] = color
            self.items[show] = {"ratingKey": show, "key": f"/library/metadata/{show}/children", "type": "show",
                                "title": title, "year": year, "contentRating": rating, "summary": summary,
                                "thumb": f"/library/metadata/{show}/thumb/{NOW}", "art": f"/library/metadata/{show}/art/{NOW}",
                                "leafCount": seasons * episodes, "viewedLeafCount": 2, "childCount": seasons,
                                "addedAt": NOW - s * 86400, "librarySectionID": 2,
                                "Guid": [{"id": f"tvdb://7{show}"}, {"id": f"tmdb://7{show}"}]}
            self.sections["2"].append(show)
            self.children[show] = []
            for sn in range(1, seasons + 1):
                key += 1
                season = str(key)
                self.colors[season] = color
                self.items[season] = {"ratingKey": season, "key": f"/library/metadata/{season}/children", "type": "season",
                                      "title": f"Season {sn}", "index": sn, "parentTitle": title, "parentRatingKey": show,
                                      "thumb": f"/library/metadata/{season}/thumb/{NOW}", "leafCount": episodes,
                                      "viewedLeafCount": 2 if sn == 1 else 0, "librarySectionID": 2}
                self.children[show].append(season)
                self.children[season] = []
                for en in range(1, episodes + 1):
                    key += 1
                    ep = str(key)
                    fname = ["fhd.mkv", "hd.mp4"][en % 2]
                    m = self.playable(ep, "episode", f"Chapter {en}", year, rating, f"Episode {en} of season {sn}.", fname, en)
                    m.update({"index": en, "parentIndex": sn, "parentTitle": f"Season {sn}", "parentRatingKey": season,
                              "grandparentTitle": title, "grandparentRatingKey": show,
                              "grandparentThumb": f"/library/metadata/{show}/thumb/{NOW}",
                              "viewCount": 1 if (sn == 1 and en <= 2) else 0})
                    m["Marker"] = [{"type": "intro", "startTimeOffset": 2000, "endTimeOffset": 8000}] + m["Marker"]
                    self.colors[ep] = color
                    self.items[ep] = m
                    self.children[season].append(ep)
        # Music: artists, albums, tracks (with LRC lyrics on the first track of each album).
        for a, (artist, color, albums) in enumerate(ARTISTS):
            key += 1
            ar = str(key)
            self.colors[ar] = color
            self.items[ar] = {"ratingKey": ar, "key": f"/library/metadata/{ar}/children", "type": "artist", "title": artist,
                              "summary": f"{artist} play quiet songs about the sea.", "thumb": f"/library/metadata/{ar}/thumb/{NOW}",
                              "art": f"/library/metadata/{ar}/art/{NOW}", "addedAt": NOW - a * 7200, "librarySectionID": 3,
                              "childCount": len(albums)}
            self.sections["3"].append(ar)
            self.children[ar] = []
            for b, (album, year, fname) in enumerate(albums):
                key += 1
                al = str(key)
                self.colors[al] = tuple(min(255, c + 25 * (b + 1)) for c in color)
                self.items[al] = {"ratingKey": al, "key": f"/library/metadata/{al}/children", "type": "album", "title": album,
                                  "parentTitle": artist, "parentRatingKey": ar, "year": year, "addedAt": NOW - (a * 2 + b) * 3600,
                                  "thumb": f"/library/metadata/{al}/thumb/{NOW}", "librarySectionID": 3,
                                  "leafCount": len(TRACKS), "Genre": [{"tag": "Folk"}]}
                self.children[ar].append(al)
                self.children[al] = []
                for t, track in enumerate(TRACKS):
                    key += 1
                    tr = str(key)
                    self.colors[tr] = self.colors[al]
                    self.items[tr] = self.track(tr, track, t + 1, album, al, artist, ar, year, fname, t == 0)
                    self.children[al].append(tr)
        # A collection and two playlists.
        key += 1
        self.collection = str(key)
        movies = self.sections["1"]
        self.items[self.collection] = {"ratingKey": self.collection, "key": f"/library/collections/{self.collection}/children",
                                       "type": "collection", "subtype": "movie", "title": "Lighthouses & Trains",
                                       "summary": "Films about keeping watch and going home.", "childCount": 3,
                                       "thumb": f"/library/metadata/{self.collection}/thumb/{NOW}", "librarySectionID": 1}
        self.colors[self.collection] = (60, 70, 40)
        self.children[self.collection] = [movies[0], movies[4], movies[5]]
        key += 1
        self.video_playlist = str(key)
        eps = [k for k, v in self.items.items() if v["type"] == "episode"]
        self.items[self.video_playlist] = {"ratingKey": self.video_playlist, "key": f"/playlists/{self.video_playlist}/items",
                                           "type": "playlist", "playlistType": "video", "title": "Road Trip", "leafCount": 3,
                                           "composite": f"/playlists/{self.video_playlist}/composite/{NOW}", "duration": 90000}
        self.children[self.video_playlist] = [movies[2], eps[0], movies[1]]
        key += 1
        self.audio_playlist = str(key)
        tracks = [k for k, v in self.items.items() if v["type"] == "track"]
        self.items[self.audio_playlist] = {"ratingKey": self.audio_playlist, "key": f"/playlists/{self.audio_playlist}/items",
                                           "type": "playlist", "playlistType": "audio", "title": "Harbour Mix", "leafCount": 5,
                                           "composite": f"/playlists/{self.audio_playlist}/composite/{NOW}", "duration": 100000}
        self.children[self.audio_playlist] = [tracks[0], tracks[5], tracks[9], tracks[14], tracks[3]]

    def track(self, rk, title, index, album, album_key, artist, artist_key, year, fname, lyrics):
        size, duration = self.files[fname]
        container = FILES[fname][2]
        codec = {"tone.m4a": "aac", "tone.flac": "flac", "tone.mp3": "mp3"}[fname]
        self.part_files[int(rk) * 10] = fname
        audio = {"id": int(rk) * 10 + 2, "streamType": 2, "selected": True, "default": True, "codec": codec, "channels": 2,
                 "bitrate": max(1, size * 8 // max(duration, 1)), "samplingRate": 44100, "displayTitle": codec.upper()}
        streams = [audio]
        if lyrics:
            sid = int(rk) * 10 + 4
            self.lyrics[sid] = LYRICS
            streams.append({"id": sid, "streamType": 4, "codec": "lrc", "format": "lrc", "key": f"/library/streams/{sid}",
                            "displayTitle": "LRC", "provider": "com.plexapp.agents.lyricfind"})
        part = {"id": int(rk) * 10, "key": f"/library/parts/{int(rk) * 10}/{NOW}/file.{fname.rsplit('.', 1)[1]}", "duration": duration,
                "file": f"/music/{artist}/{album}/{index:02d} {title}.{fname.rsplit('.', 1)[1]}", "size": size, "container": container,
                "Stream": streams}
        media = {"id": int(rk) * 10 + 1, "duration": duration, "bitrate": audio["bitrate"], "audioCodec": codec, "audioChannels": 2,
                 "container": container, "Part": [part]}
        return {"ratingKey": rk, "key": f"/library/metadata/{rk}", "type": "track", "title": title, "index": index, "parentIndex": 1,
                "parentTitle": album, "parentRatingKey": album_key, "grandparentTitle": artist, "grandparentRatingKey": artist_key,
                "parentThumb": f"/library/metadata/{album_key}/thumb/{NOW}", "thumb": f"/library/metadata/{album_key}/thumb/{NOW}",
                "parentYear": year, "duration": duration, "addedAt": NOW, "librarySectionID": 3, "viewCount": 0, "Media": [media]}

    def playable(self, rk, kind, title, year, rating, summary, fname, i):
        size, duration = self.files[fname]
        container = FILES[fname][2]
        hdr = fname == "uhd.mkv"
        width, height = (1280, 720) if fname in ("hd.mp4", "long.mp4") else (1920, 1080)
        vcodec = "hevc" if hdr else "h264"
        acodec, channels = ("ac3", 6) if hdr else ("aac", 2)
        kbps = max(1, size * 8 // max(duration, 1))
        video = {"id": 1, "streamType": 1, "default": True, "codec": vcodec, "bitrate": max(1, kbps - 200),
                 "bitDepth": 10 if hdr else 8, "width": width, "height": height, "frameRate": 24.0,
                 "displayTitle": f"{height}p ({vcodec.upper()})"}
        if hdr:
            video.update({"colorTrc": "smpte2084", "colorPrimaries": "bt2020", "displayTitle": "1080p HDR10 (HEVC Main 10)"})
        audio = {"id": 2, "streamType": 2, "selected": True, "default": True, "codec": acodec, "channels": channels,
                 "bitrate": 384 if hdr else 192, "languageCode": "eng", "displayTitle": "English",
                 "extendedDisplayTitle": f"English ({acodec.upper()} {'5.1' if channels == 6 else 'Stereo'})"}
        sub = {"id": 3, "streamType": 3, "codec": "srt", "languageCode": "eng", "displayTitle": "English (SRT External)",
               "key": f"/library/streams/{rk}3"}
        self.part_files[int(rk) * 10] = fname
        part = {"id": int(rk) * 10, "key": f"/library/parts/{int(rk) * 10}/{NOW}/file.{container}", "duration": duration,
                "file": f"/media/{title}.{container}", "size": size, "container": container, "indexes": "sd",
                "Stream": [video, audio, sub]}
        media = {"id": int(rk) * 10 + 1, "duration": duration, "bitrate": kbps, "width": width, "height": height,
                 "videoCodec": vcodec, "audioCodec": acodec, "audioChannels": channels, "container": container,
                 "videoResolution": "1080" if height == 1080 else "720", "Part": [part]}
        return {"ratingKey": rk, "key": f"/library/metadata/{rk}", "guid": f"plex://{kind}/mock{rk}", "type": kind,
                "title": title, "year": year, "contentRating": rating, "summary": summary, "duration": duration,
                "thumb": f"/library/metadata/{rk}/thumb/{NOW}", "art": f"/library/metadata/{rk}/art/{NOW}",
                "addedAt": NOW - i * 3600, "viewOffset": 9000 if i == 1 else None, "viewCount": 0,
                "audienceRating": round(6.5 + (i % 4) * 0.6, 1), "librarySectionID": 1 if kind == "movie" else 2,
                "Genre": [{"tag": ["Drama", "Adventure", "Mystery", "Comedy"][i % 4]}],
                "Director": [{"tag": "A. Placeholder"}], "Role": [{"tag": "Sam Example", "role": "Lead"}],
                "Marker": [{"type": "credits", "startTimeOffset": max(0, duration - 5000), "endTimeOffset": duration}],
                "Chapter": [{"id": n + 1, "index": n + 1, "tag": tag, "startTimeOffset": duration * n // 4,
                             "endTimeOffset": duration * (n + 1) // 4} for n, tag in enumerate(CHAPTERS)],
                # Made-up IDs at other databases (trackers use them).
                "Guid": ([{"id": f"imdb://tt9{rk}"}, {"id": f"tmdb://9{rk}"}] if kind == "movie"
                         else [{"id": f"tvdb://8{rk}"}, {"id": f"imdb://tt8{rk}"}]),
                "Media": [media]}


def poster_png(color, w, h, seed):
    """A gradient poster with a couple of soft discs: plain zlib PNG, no imaging library."""
    r0, g0, b0 = color
    rnd = random.Random(seed)
    cx, cy, rad = rnd.uniform(0.2, 0.8) * w, rnd.uniform(0.2, 0.6) * h, rnd.uniform(0.25, 0.45) * w
    rows = []
    for y in range(h):
        t = y / max(h - 1, 1)
        row = bytearray(b"\x00")
        for x in range(w):
            k = 1.0 - 0.65 * t
            d = ((x - cx) ** 2 + (y - cy) ** 2) ** 0.5
            glow = max(0.0, 1 - d / rad) * 0.55
            row += bytes((min(255, int(r0 * k + 230 * glow)), min(255, int(g0 * k + 190 * glow)), min(255, int(b0 * k + 110 * glow))))
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + \
        chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")

# ---------------------------------------------------------------------------------------------- state


class State:
    def __init__(self, convert_seconds, pin_polls):
        self.lock = threading.Lock()
        self.convert_seconds = convert_seconds
        self.pin_polls = pin_polls
        self.pins = {}
        self.queues = {}  # queue id -> {item id -> item}
        self.next_id = 1
        self.timeline = []   # every /:/timeline, /:/progress and /:/scrobble call, for tests
        self.streams = []    # every transcoder decision and start, for tests
        self.sessions = {}   # transcode session id -> state
        self.posters = {}
        self.trackers = []   # every tracker history update, for tests: {"tracker", "body"}
        self.tracker_polls = {}

    def new_id(self):
        with self.lock:
            self.next_id += 1
            return self.next_id


def clean(obj):
    if isinstance(obj, dict):
        return {k: clean(v) for k, v in obj.items() if v is not None}
    if isinstance(obj, list):
        return [clean(v) for v in obj]
    return obj


CAT = None
STATE = None
PORT = 32400

# ---------------------------------------------------------------------------------------------- HTTP


LATENCY = float(os.environ.get("MOCK_LATENCY", "0"))
OUTAGE = {"on": False}  # while on, every request is dropped unanswered: how tests lose the connection


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "MockPlex/1.0"

    def log_message(self, fmt, *args):
        if os.environ.get("MOCK_LOG"):
            super().log_message(fmt, *args)

    # --- helpers
    def send_json(self, obj, status=200, headers=None):
        body = json.dumps(clean(obj)).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def send_status(self, status, headers=None):
        self.send_response(status)
        self.send_header("Content-Length", "0")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()

    def mc(self, **kw):
        return {"MediaContainer": {k: v for k, v in kw.items() if v is not None}}

    def token(self, q):
        return self.headers.get("X-Plex-Token") or q.get("X-Plex-Token", [None])[0]

    def token_ok(self, q):
        return self.token(q) in (TOKEN, KID_TOKEN)

    def send_file(self, path, content_type):
        size = os.path.getsize(path)
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        status = 200
        if rng:
            m = re.match(r"bytes=(\d*)-(\d*)$", rng.strip())
            if not m or (m.group(1) == "" and m.group(2) == ""):
                return self.send_status(416, {"Content-Range": f"bytes */{size}"})
            if m.group(1) == "":
                start = max(0, size - int(m.group(2)))
            else:
                start = int(m.group(1))
                if m.group(2):
                    end = min(int(m.group(2)), size - 1)
            if start >= size or start > end:
                return self.send_status(416, {"Content-Range": f"bytes */{size}"})
            status = 206
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if self.command == "HEAD":
            return
        throttle = float(os.environ.get("MOCK_THROTTLE", "0"))  # seconds per MiB, to watch progress in the apps
        with open(path, "rb") as f:
            f.seek(start)
            left = end - start + 1
            while left > 0:
                buf = f.read(min(1 << 20, left))
                if not buf:
                    break
                try:
                    self.wfile.write(buf)
                except (BrokenPipeError, ConnectionResetError):
                    return
                left -= len(buf)
                if throttle:
                    time.sleep(throttle)

    # --- trackers: just enough of each service's sign-in and history APIs for the apps' end-to-end runs
    def tracker(self, method, p, q):
        def body():
            try:
                return json.loads(getattr(self, "body", b"") or b"{}")
            except ValueError:
                return dict((k, v[0]) for k, v in parse_qs(getattr(self, "body", b"").decode()).items())

        def record(name):
            STATE.trackers.append({"tracker": name, "body": body(), "auth": self.headers.get("Authorization", "")})

        def second_poll(name):
            STATE.tracker_polls[name] = STATE.tracker_polls.get(name, 0) + 1
            return STATE.tracker_polls[name] >= 2

        if p == "/mock/trackers":
            return self.send_json(STATE.trackers)
        if p == "/trakt/oauth/device/code" and method == "POST":
            return self.send_json({"device_code": "mock-device", "user_code": "MOCK1234", "verification_url": "https://trakt.tv/activate",
                                   "expires_in": 600, "interval": 1})
        if p == "/trakt/oauth/device/token" and method == "POST":
            if not second_poll("trakt"):
                return self.send_json({}, 400)  # pending
            return self.send_json({"access_token": "trakt-token", "refresh_token": "trakt-refresh", "expires_in": 7776000,
                                   "created_at": int(time.time()), "token_type": "bearer"})
        if p == "/trakt/sync/history" and method == "POST":
            if self.headers.get("Authorization") != "Bearer trakt-token":
                return self.send_json({"error": "unauthorized"}, 401)
            record("trakt")
            return self.send_json({"added": {"movies": len(body().get("movies", [])), "episodes": len(body().get("episodes", []))}}, 201)
        if p == "/simkl/oauth/pin" and method == "GET":
            return self.send_json({"result": "OK", "device_code": "DEVICE_CODE", "user_code": "MOCK5", "verification_url": "https://simkl.com/pin/",
                                   "expires_in": 900, "interval": 1})
        if p.startswith("/simkl/oauth/pin/") and method == "GET":
            if not second_poll("simkl"):
                return self.send_json({"result": "KO", "message": "Authorization pending"})
            return self.send_json({"result": "OK", "access_token": "simkl-token"})
        if p == "/simkl/sync/history" and method == "POST":
            if self.headers.get("Authorization") != "Bearer simkl-token":
                return self.send_json({"error": "unauthorized"}, 401)
            record("simkl")
            return self.send_json({"added": {"movies": 1}}, 201)
        if p == "/anilist/graphql" and method == "POST":
            if self.headers.get("Authorization") != "Bearer anilist-token":
                return self.send_json({"errors": [{"message": "Invalid token"}]}, 400)
            b = body()
            if "SaveMediaListEntry" in b.get("query", ""):
                record("anilist")
                v = b.get("variables", {})
                return self.send_json({"data": {"SaveMediaListEntry": {"id": 1, "progress": v.get("progress"), "status": v.get("status")}}})
            return self.send_json({"data": {"Media": {"id": 101, "episodes": 12, "mediaListEntry": {"progress": 0}}}})
        if p == "/mal/oauth2/token" and method == "POST":
            return self.send_json({"access_token": "mal-token", "refresh_token": "mal-refresh", "expires_in": 2678400, "token_type": "Bearer"})
        if p == "/mal/v2/anime" and method == "GET":
            return self.send_json({"data": [{"node": {"id": 202, "title": q.get("q", [""])[0], "num_episodes": 12}}]})
        m = re.match(r"^/mal/v2/anime/(\d+)/my_list_status$", p)
        if m and method == "PATCH":
            if self.headers.get("Authorization") != "Bearer mal-token":
                return self.send_json({"error": "invalid_token"}, 401)
            record("mal")
            return self.send_json({"status": body().get("status"), "num_episodes_watched": int(body().get("num_watched_episodes", 0))})
        return self.send_json({"error": "not found"}, 404)

    # --- routing
    def do_HEAD(self):
        self.do_GET()

    def do_DELETE(self):
        self.route("DELETE")

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        self.body = self.rfile.read(length) if length else b""
        self.route("POST")

    def do_PUT(self):
        self.route("PUT")

    def do_PATCH(self):
        length = int(self.headers.get("Content-Length") or 0)
        self.body = self.rfile.read(length) if length else b""
        self.route("PATCH")

    def do_GET(self):
        self.route("GET")

    def route(self, method):
        u = urlparse(self.path)
        p, q = u.path.rstrip("/") or "/", parse_qs(u.query)

        # The tests' switches: /mock/offline, /mock/online, and /mock/latency?seconds=0.5.
        if p in ("/mock/offline", "/mock/online"):
            OUTAGE["on"] = p == "/mock/offline"
            return self.send_json({"offline": OUTAGE["on"]})
        if p == "/mock/latency":
            global LATENCY
            LATENCY = float(q.get("seconds", ["0"])[0])
            return self.send_json({"latency": LATENCY})
        if OUTAGE["on"]:
            self.close_connection = True
            self.connection.close()
            return None

        # Two more addresses for the connection tests: one that takes five seconds, one that's somebody else's server.
        if p == "/slow/identity":
            time.sleep(5)
            return self.send_json(self.mc(machineIdentifier=MACHINE, version="1.43.4.10903", claimed=True))
        if p == "/other/identity":
            return self.send_json(self.mc(machineIdentifier="someone-elses-server", version="1.43.4.10903", claimed=True))
        # MOCK_LATENCY (seconds): plex.tv and the server answer as slowly as they do in real life.
        if LATENCY:
            time.sleep(LATENCY)

        # Trackers (Trakt, Simkl, AniList, MyAnimeList) ----------------------------------------------------
        if p.startswith(("/trakt/", "/simkl/", "/anilist/", "/mal/")) or p == "/mock/trackers":
            return self.tracker(method, p, q)

        # plex.tv ---------------------------------------------------------------------------------------
        # Sign-in with a password, like Plex's: demo / siphon-demo works; "twostep" also needs code 123456.
        if p == "/api/v2/users/signin" and method == "POST":
            form = {k: v[0] for k, v in parse_qs((self.body or b"").decode()).items()}
            login, password, code = form.get("login", ""), form.get("password", ""), form.get("verificationCode")
            if password != "siphon-demo" or login.lower() not in ("demo", "demo@example.com", "twostep"):
                return self.send_json({"errors": [{"code": 1001, "message": "User could not be authenticated", "status": 401}]}, 401)
            if login.lower() == "twostep" and code != "123456":
                return self.send_json({"errors": [{"code": 1029, "message": "Please enter the verification code", "status": 401}]}, 401)
            return self.send_json({"id": 1, "uuid": "mockuser", "username": "siphon-demo", "authToken": TOKEN}, 201)
        if p == "/api/v2/pins" and method == "POST":
            pid = STATE.new_id()
            strong = q.get("strong", ["false"])[0] == "true"
            code = "".join(random.choice("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") for _ in range(25 if strong else 4))
            STATE.pins[pid] = {"id": pid, "code": code, "polls": 0}
            return self.send_json({"id": pid, "code": code, "authToken": None, "expiresIn": 900,
                                   "clientIdentifier": self.headers.get("X-Plex-Client-Identifier")}, 201)
        m = re.match(r"^/api/v2/pins/(\d+)$", p)
        if m:
            pin = STATE.pins.get(int(m.group(1)))
            if not pin:
                return self.send_json({"errors": [{"code": 1020, "message": "Not found"}]}, 404)
            pin["polls"] += 1
            token = TOKEN if pin["polls"] > STATE.pin_polls else None
            return self.send_json({"id": pin["id"], "code": pin["code"], "authToken": token, "expiresIn": 900})
        if p == "/api/v2/user":
            if not self.token_ok(q):
                return self.send_json({"errors": [{"code": 1001, "message": "User could not be authenticated"}]}, 401)
            if self.token(q) == KID_TOKEN:
                return self.send_json({"id": 2, "uuid": "mockkid", "username": "", "title": "Robin", "email": "", "thumb": "",
                                       "restricted": True, "home": True, "subscription": {"active": True, "status": "Active",
                                       "plan": "lifetime"}, "roles": ["plexpass"]})
            return self.send_json({"id": 1, "uuid": "mockuser", "username": "siphon-demo", "title": "Siphon Demo",
                                   "email": "demo@example.com", "thumb": "", "home": True, "subscription": {"active": True, "status": "Active",
                                   "plan": "lifetime"}, "roles": ["plexpass"]})
        if p == "/api/v2/home/users":
            if not self.token_ok(q):
                return self.send_json({"errors": [{"code": 1001}]}, 401)
            return self.send_json({"id": 77, "name": "Mock Home", "users": HOME_USERS})
        m = re.match(r"^/api/v2/home/users/([\w-]+)/switch$", p)
        if m and method == "POST":
            if not self.token_ok(q):
                return self.send_json({"errors": [{"code": 1001}]}, 401)
            user = next((u for u in HOME_USERS if u["uuid"] == m.group(1)), None)
            if user is None:
                return self.send_json({"errors": [{"code": 1020, "message": "Not found"}]}, 404)
            if user["protected"] and q.get("pin", [""])[0] != KID_PIN:
                return self.send_json({"errors": [{"code": 1041, "message": "Invalid PIN"}]}, 403)
            return self.send_json({**user, "authToken": KID_TOKEN if user["uuid"] == "mockkid" else TOKEN})
        if p == "/api/v2/resources":
            if not self.token_ok(q):
                return self.send_json({"errors": [{"code": 1001}]}, 401)
            host = self.headers.get("Host", f"127.0.0.1:{PORT}").split(":")[0]
            return self.send_json([{"name": "Mock Server", "product": "Plex Media Server", "productVersion": "1.43.4.10903",
                                    "platform": "Linux", "clientIdentifier": MACHINE, "provides": "server", "owned": True,
                                    "accessToken": self.token(q), "httpsRequired": False, "presence": True,
                                    "connections": [{"protocol": "http", "address": host, "port": PORT,
                                                     "uri": f"http://{host}:{PORT}", "local": True, "relay": False, "IPv6": False}]}])

        # Plex Media Server ------------------------------------------------------------------------------
        m = re.match(r"^/video/:/transcode/universal/session/([\w-]+)/base/(index\.m3u8|\d{5}\.ts)$", p)
        if m:
            return self.send_hls(m.group(1), m.group(2))
        if p == "/identity":
            return self.send_json(self.mc(machineIdentifier=MACHINE, version="1.43.4.10903", claimed=True))
        if not self.token_ok(q):
            return self.send_status(401)
        if p == "/":
            return self.send_json(self.mc(friendlyName="Mock Server", machineIdentifier=MACHINE, version="1.43.4.10903",
                                          myPlex=True, myPlexSubscription=True, allowSync=True, transcoderVideo=True,
                                          platform="Linux"))
        if p == "/:/prefs":
            return self.send_json(self.mc(Setting=[{"id": "hevcEncodingMode", "value": 2, "type": "int"},
                                                   {"id": "HardwareAcceleratedCodecs", "value": True, "type": "bool"}]))
        if p == "/library/sections":
            return self.send_json(self.mc(size=3, Directory=[
                {"key": "1", "title": "Movies", "type": "movie", "thumb": "", "art": ""},
                {"key": "2", "title": "TV Shows", "type": "show", "thumb": "", "art": ""},
                {"key": "3", "title": "Music", "type": "artist", "thumb": "", "art": ""}]))
        m = re.match(r"^/library/sections/(\d+)/collections$", p)
        if m:
            found = [CAT.items[CAT.collection]] if m.group(1) == "1" else []
            return self.send_json(self.mc(size=len(found), Metadata=found))
        m = re.match(r"^/library/sections/(\d+)/all$", p)
        if m:
            keys = CAT.sections.get(m.group(1), [])
            # Music sections list artists (type 8), albums (9) or tracks (10).
            kind = q.get("type", [""])[0]
            if m.group(1) == "3" and kind in ("9", "10"):
                want = "album" if kind == "9" else "track"
                keys = [k for k, v in CAT.items.items() if v["type"] == want]
            sort = q.get("sort", ["titleSort"])[0]
            items = [CAT.items[k] for k in keys]
            # Plex's string filter: title=x keeps titles containing x, ignoring case.
            if q.get("title"):
                needle = q["title"][0].lower()
                items = [it for it in items if needle in it["title"].lower()]
            if sort.startswith("addedAt"):
                items.sort(key=lambda x: x.get("addedAt", 0), reverse=sort.endswith(":desc"))
            else:
                items.sort(key=lambda x: x["title"].lower().removeprefix("the "))
            start = int(self.headers.get("X-Plex-Container-Start") or q.get("X-Plex-Container-Start", ["0"])[0])
            size = int(self.headers.get("X-Plex-Container-Size") or q.get("X-Plex-Container-Size", ["50"])[0])
            page = items[start:start + size]
            return self.send_json(self.mc(size=len(page), totalSize=len(items), offset=start, Metadata=page))
        # Like Plex, markers and chapters only come when asked for.
        def markers(items):
            left_out = {name for name, ask in (("Marker", "includeMarkers"), ("Chapter", "includeChapters")) if q.get(ask) != ["1"]}
            return [{k: v for k, v in it.items() if k not in left_out} for it in items]
        m = re.match(r"^/library/metadata/([\d,]+)$", p)
        if m and method == "GET":
            found = markers([self.with_extra_subs(CAT.items[k]) for k in m.group(1).split(",") if k in CAT.items])
            return self.send_json(self.mc(size=len(found), allowSync=True, Metadata=found)) if found else self.send_status(404)
        m = re.match(r"^/library/metadata/(\d+)/allLeaves$", p)
        if m:
            leaves = markers([CAT.items[e] for season in CAT.children.get(m.group(1), []) for e in CAT.children.get(season, [])])
            return self.send_json(self.mc(size=len(leaves), Metadata=leaves))
        m = re.match(r"^/library/metadata/(\d+)/children$", p)
        if m:
            kids = markers([CAT.items[k] for k in CAT.children.get(m.group(1), [])])
            return self.send_json(self.mc(size=len(kids), Metadata=kids))
        m = re.match(r"^/library/collections/(\d+)/children$", p)
        if m:
            kids = [CAT.items[k] for k in CAT.children.get(m.group(1), [])]
            return self.send_json(self.mc(size=len(kids), Metadata=kids))
        if p == "/playlists":
            kind = q.get("playlistType", [None])[0]
            found = [CAT.items[k] for k in (CAT.video_playlist, CAT.audio_playlist) if kind in (None, CAT.items[k]["playlistType"])]
            return self.send_json(self.mc(size=len(found), Metadata=found))
        m = re.match(r"^/playlists/(\d+)/items$", p)
        if m:
            kids = [CAT.items[k] for k in CAT.children.get(m.group(1), [])]
            return self.send_json(self.mc(size=len(kids), Metadata=kids)) if kids else self.send_status(404)
        m = re.match(r"^/playlists/(\d+)/composite/\d+$", p)
        if m:
            return self.send_poster(m.group(1), False, 300, 300)
        m = re.match(r"^/hubs/sections/(\d+)$", p)
        if m:
            sec = m.group(1)
            items = [CAT.items[k] for k in CAT.sections.get(sec, [])]
            hubs = [{"key": f"/hubs/sections/{sec}/recent", "title": "Recently Added", "type": items[0]["type"] if items else "mixed",
                     "hubIdentifier": f"{sec}.recent", "more": False, "size": len(items), "Metadata": sorted(items, key=lambda x: -x.get("addedAt", 0))}]
            if sec == "1":
                hubs.append({"key": "/hubs/sections/1/unwatched", "title": "Unwatched", "type": "movie", "hubIdentifier": "1.unwatched",
                             "more": False, "size": 4, "Metadata": [i for i in items if not i.get("viewCount")][:4]})
            if sec == "3":
                albums = [v for v in CAT.items.values() if v["type"] == "album"]
                hubs.append({"key": "/hubs/sections/3/albums", "title": "Recently Added Albums", "type": "album",
                             "hubIdentifier": "3.albums.recent", "more": False, "size": len(albums), "Metadata": albums})
            return self.send_json(self.mc(size=len(hubs), Hub=hubs))
        m = re.match(r"^/library/metadata/(\d+)/subtitles$", p)
        if m and m.group(1) in CAT.items:
            rk = m.group(1)
            if method == "GET":
                lang = q.get("language", ["eng"])[0]
                found = [{"id": 900 + i, "key": f"/library/metadata/{rk}/subtitles/os-{i}", "codec": "srt", "languageCode": lang,
                          "language": "English" if lang == "eng" else lang, "displayTitle": f"{'English' if lang == 'eng' else lang} ({p_})",
                          "providerTitle": p_, "score": 98 - i * 7, "hearingImpaired": i == 1, "forced": False, "streamType": 3}
                         for i, p_ in enumerate(["OpenSubtitles", "OpenSubtitles", "Podnapisi"])]
                return self.send_json(self.mc(size=len(found), Stream=found))
            if method == "PUT":
                key = q.get("key", [""])[0]
                if not key.startswith(f"/library/metadata/{rk}/subtitles/"):
                    return self.send_status(400)
                sid = int(rk) * 10 + 5 + len(CAT.extra_subs.get(rk, []))
                CAT.extra_subs.setdefault(rk, []).append({"id": sid, "streamType": 3, "codec": "srt", "languageCode": "eng",
                                                          "displayTitle": "English (SRT External, OpenSubtitles)", "key": f"/library/streams/{sid}"})
                return self.send_status(200)
        m = re.match(r"^/library/metadata/(\d+)/(thumb|art)/\d+$", p)
        if m:
            return self.send_poster(m.group(1), m.group(2) == "art", 240, 360)
        if p == "/photo/:/transcode":
            url = q.get("url", [""])[0]
            m = re.match(r"^/library/metadata/(\d+)/(thumb|art)", url)
            if not m:
                return self.send_status(404)
            w = min(int(q.get("width", ["240"])[0]), 600)
            h = min(int(q.get("height", ["360"])[0]), 600)
            return self.send_poster(m.group(1), m.group(2) == "art", w, h)
        # Preview pictures for the timeline: the whole file (Roku's BIF format), or the one nearest a time.
        m = re.match(r"^/library/parts/(\d+)/indexes/sd(?:/(\d+))?$", p)
        if m and int(m.group(1)) in CAT.part_files:
            step = 2000
            frames = [poster_png((30 + i * 13 % 200, 60 + i * 29 % 160, 50 + i * 47 % 170), 160, 90, str(i))
                      for i in range(max(1, CAT.files[CAT.part_files[int(m.group(1))]][1] // step))]
            body = frames[min(len(frames) - 1, int(m.group(2)) // step)] if m.group(2) else bif(frames, step)
            self.send_response(200)
            self.send_header("Content-Type", "image/png" if m.group(2) else "application/octet-stream")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            return self.wfile.write(body) if self.command != "HEAD" else None
        m = re.match(r"^/library/parts/(\d+)$", p)
        if m and method == "PUT":
            STATE.streams.append({"path": p, **{k: v[0] for k, v in q.items() if k != "X-Plex-Token"}})
            return self.send_status(200)
        m = re.match(r"^/library/parts/(\d+)/\d+/file\.\w+$", p)
        if m:
            path = self.part_path(int(m.group(1)))
            return self.send_file(path, "application/octet-stream") if path else self.send_status(404)
        m = re.match(r"^/library/streams/(\d+)$", p)
        if m and int(m.group(1)) in CAT.lyrics:
            body = CAT.lyrics[int(m.group(1))].encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if m:
            # A line every three seconds for the whole 30 s clip, so a screenshot at any moment shows one.
            body = "".join(f"{i + 1}\n00:00:{i * 3:02d},000 --> 00:00:{i * 3 + 2:02d},900\nSubtitle line {i + 1} from the mock server.\n\n"
                           for i in range(10)).encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if p in ("/hubs", "/hubs/home/recentlyAdded", "/hubs/continueWatching"):
            movies = [CAT.items[k] for k in CAT.sections["1"]]
            eps = [CAT.items[k] for k in CAT.items if CAT.items[k]["type"] == "episode"]
            cont = [movies[1], eps[2]]
            hubs = [{"key": "/hubs/continueWatching", "title": "Continue Watching", "type": "mixed",
                     "hubIdentifier": "home.continue", "more": False, "size": len(cont), "Metadata": cont},
                    {"key": "/hubs/home/recentlyAdded", "title": "Recently Added", "type": "movie",
                     "hubIdentifier": "home.movies.recent", "more": True, "size": 6, "Metadata": movies[:6]}]
            return self.send_json(self.mc(size=len(hubs), Hub=hubs))
        if p == "/hubs/search":
            needle = q.get("query", [""])[0].lower()
            limit = int(q.get("limit", ["10"])[0])
            names = [("movie", "Movies"), ("show", "Shows"), ("episode", "Episodes"), ("collection", "Collections"),
                     ("artist", "Artists"), ("album", "Albums"), ("track", "Tracks")]
            hubs = []
            for kind, title in names:
                hits = [v for v in CAT.items.values() if needle and v["type"] == kind and needle in v["title"].lower()]
                if hits:
                    hubs.append({"title": title, "type": kind, "hubIdentifier": kind, "size": len(hits[:limit]), "Metadata": hits[:limit]})
            return self.send_json(self.mc(size=len(hubs), Hub=hubs))
        if p in ("/:/timeline", "/:/progress", "/:/scrobble", "/:/unscrobble"):
            STATE.timeline.append({"path": p, **{k: v[0] for k, v in q.items() if k != "X-Plex-Token"}})
            rk = q.get("ratingKey", q.get("key", [""]))[0]
            item = CAT.items.get(rk)
            if item is not None:
                if p == "/:/scrobble":
                    item["viewCount"] = 1
                    item["viewOffset"] = None
                elif p == "/:/unscrobble":
                    item["viewCount"] = 0
                elif "time" in q:
                    item["viewOffset"] = int(q["time"][0])
            return self.send_json(self.mc(size=0))
        if p == "/:/rate" and method == "PUT":
            item = CAT.items.get(q.get("key", [""])[0])
            if item is None:
                return self.send_status(404)
            rating = float(q.get("rating", ["-1"])[0])
            item["userRating"] = None if rating < 0 else max(0.0, min(10.0, rating))
            return self.send_status(200)
        if p == "/mock/timeline":
            return self.send_json(STATE.timeline)
        if p == "/mock/streams":
            return self.send_json(STATE.streams)

        # Streaming (v0.3) ---------------------------------------------------------------------------------
        if p == "/video/:/transcode/universal/decision":
            rk = q.get("path", [""])[0].rsplit("/", 1)[-1]
            item = CAT.items.get(rk)
            if item is None or "Media" not in item:
                return self.send_json(self.mc(generalDecisionCode=2000, generalDecisionText="Unknown item"), 400)
            STATE.streams.append({"path": p, **{k: v[0] for k, v in q.items() if k != "X-Plex-Token"},
                                  "profileExtra": self.headers.get("X-Plex-Client-Profile-Extra")})
            media = json.loads(json.dumps(item["Media"][0]))
            media["selected"] = True
            media["Part"][0]["decision"] = "transcode"
            return self.send_json(self.mc(size=1, generalDecisionCode=1001, generalDecisionText="Direct play not available; Conversion OK.",
                                          transcodeDecisionCode=1001, transcodeDecisionText="Conversion OK.",
                                          Metadata=[{**{k: v for k, v in item.items() if k != "Media"}, "Media": [media]}]))
        if p == "/video/:/transcode/universal/start.m3u8":
            rk = q.get("path", [""])[0].rsplit("/", 1)[-1]
            item = CAT.items.get(rk)
            session = q.get("session", [""])[0]
            if item is None or "Media" not in item or not re.fullmatch(r"[\w-]{6,64}", session):
                return self.send_status(400)
            kbps = int(q.get("maxVideoBitrate", ["4000"])[0])
            size = q.get("videoResolution", ["1280x720"])[0]
            STATE.streams.append({"path": p, **{k: v[0] for k, v in q.items() if k != "X-Plex-Token"},
                                  "profileExtra": self.headers.get("X-Plex-Client-Profile-Extra")})
            STATE.sessions[session] = {"file": CAT.part_files[int(item["Media"][0]["Part"][0]["id"])], "kbps": kbps, "size": size,
                                       "offset": float(q.get("offset", ["0"])[0]), "dir": None, "lock": threading.Lock()}
            body = (f"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH={kbps * 1000},RESOLUTION={size},CODECS=\"avc1.64001f,mp4a.40.2\"\n"
                    f"session/{session}/base/index.m3u8\n").encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.apple.mpegurl")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            return self.wfile.write(body) if self.command != "HEAD" else None
        if p == "/video/:/transcode/universal/ping":
            session = q.get("session", [""])[0]
            STATE.streams.append({"path": p, "session": session})
            return self.send_status(200 if session in STATE.sessions else 404)
        if p == "/video/:/transcode/universal/stop":
            sess = STATE.sessions.pop(q.get("session", [""])[0], None)
            if sess and sess["dir"]:
                shutil.rmtree(sess["dir"], ignore_errors=True)
            return self.send_status(200)

        # Downloads queue --------------------------------------------------------------------------------
        if p == "/downloadQueue" and method == "POST":
            qid = STATE.new_id()
            STATE.queues[qid] = {}
            return self.send_json(self.mc(size=1, DownloadQueue=[{"id": qid, "itemCount": 0, "status": "deciding"}]))
        m = re.match(r"^/downloadQueue/(\d+)/add$", p)
        if m and method == "POST":
            queue = STATE.queues.get(int(m.group(1)))
            if queue is None:
                return self.send_status(404)
            key = q.get("keys", [""])[0]
            rk = key.rsplit("/", 1)[-1]
            if rk not in CAT.items:
                return self.send_status(400)
            if self.headers.get("X-Plex-Client-Profile-Extra") is None and q.get("directPlay", ["1"])[0] == "0":
                return self.send_status(400)
            iid = STATE.new_id()
            extra = self.headers.get("X-Plex-Client-Profile-Extra") or ""
            wanted = re.search(r"container=(\w+)", extra)
            # Serve a real file in the container the client asked for (MKV for conversions, MP4 for remuxes).
            media_file = "fhd.mkv" if wanted and wanted.group(1) == "mkv" else "hd.mp4"
            queue[iid] = {"id": iid, "key": key, "added": time.time(), "deleted": False, "file": media_file,
                          "params": {k: v[0] for k, v in q.items() if k != "X-Plex-Token"},
                          "profileExtra": self.headers.get("X-Plex-Client-Profile-Extra")}
            return self.send_json(self.mc(size=1, AddedQueueItems=[{"id": iid, "key": key}]))
        m = re.match(r"^/downloadQueue/(\d+)/items$", p)
        if m and method == "GET":
            queue = STATE.queues.get(int(m.group(1)))
            if queue is None:
                return self.send_status(404)
            return self.send_json(self.mc(size=len(queue), DownloadQueueItem=[self.queue_item(int(m.group(1)), i) for i in queue.values()]))
        m = re.match(r"^/downloadQueue/(\d+)/items/(\d+)$", p)
        if m and method == "DELETE":
            queue = STATE.queues.get(int(m.group(1)), {})
            if queue.pop(int(m.group(2)), None) is None:
                return self.send_status(404)
            return self.send_status(200)
        m = re.match(r"^/downloadQueue/(\d+)/items/(\d+)/restart$", p)
        if m and method == "POST":
            item = STATE.queues.get(int(m.group(1)), {}).get(int(m.group(2)))
            if not item:
                return self.send_status(404)
            item["added"] = time.time()
            return self.send_status(200)
        m = re.match(r"^/downloadQueue/(\d+)/item/(\d+)/media$", p)
        if m:
            item = STATE.queues.get(int(m.group(1)), {}).get(int(m.group(2)))
            if not item:
                return self.send_status(404)
            status, _ = self.progress(int(m.group(1)), item)
            if status != "available":
                return self.send_status(503, {"Retry-After": "2"})
            name = item.get("file", "hd.mp4")
            return self.send_file(os.path.join(MEDIA, name), "video/x-matroska" if name.endswith(".mkv") else "video/mp4")
        return self.send_status(404)

    # --- download queue simulation
    def progress(self, qid, item):
        """Items convert one after another, like Plex does."""
        queue = STATE.queues[qid]
        ahead = [i for i in queue.values() if i["added"] < item["added"] or (i["added"] == item["added"] and i["id"] < item["id"])]
        start = item["added"] + 0.5 + len(ahead) * STATE.convert_seconds
        elapsed = time.time() - start
        if elapsed < 0:
            return ("deciding" if time.time() - item["added"] < 0.5 else "waiting"), 0.0
        if elapsed < STATE.convert_seconds:
            return "processing", min(99.0, 100.0 * elapsed / STATE.convert_seconds)
        return "available", 100.0

    def queue_item(self, qid, item):
        status, pct = self.progress(qid, item)
        out = {"id": item["id"], "queueId": qid, "key": item["key"], "status": status}
        size = os.path.getsize(os.path.join(MEDIA, item.get("file", "hd.mp4")))
        if status == "processing":
            out["TranscodeSession"] = {"key": f"mock-{item['id']}", "progress": round(pct, 1), "speed": 6.4,
                                       "size": int(size * pct / 100), "transcodeHwRequested": True,
                                       "transcodeHwFullPipeline": True, "videoDecision": "transcode"}
        if status == "available":
            out["fileSize"] = size
        return out

    def with_extra_subs(self, item):
        extra = CAT.extra_subs.get(item["ratingKey"])
        if not extra:
            return item
        out = json.loads(json.dumps(item))
        out["Media"][0]["Part"][0]["Stream"] += extra
        return out

    def send_hls(self, session, name):
        """The transcoder's HLS for a session: rendered once with ffmpeg (H.264 and AAC in MPEG-TS), then served."""
        sess = STATE.sessions.get(session)
        if sess is None:
            return self.send_status(404)
        with sess["lock"]:
            if sess["dir"] is None:
                if shutil.which("ffmpeg") is None:
                    return self.send_status(503)
                out = tempfile.mkdtemp(prefix="mock-hls-")
                w, h = sess["size"].split("x")
                cmd = ["ffmpeg", "-y", "-loglevel", "error", "-ss", f"{sess['offset']:.3f}", "-i", os.path.join(MEDIA, sess["file"]),
                       "-c:v", "libx264", "-preset", "ultrafast", "-g", "48", "-b:v", f"{sess['kbps']}k", "-vf", f"scale={w}:{h}",
                       "-c:a", "aac", "-b:a", "128k", "-ac", "2", "-f", "hls", "-hls_time", "4", "-hls_playlist_type", "vod",
                       "-hls_segment_filename", os.path.join(out, "%05d.ts"), os.path.join(out, "index.m3u8")]
                if subprocess.run(cmd).returncode != 0:
                    shutil.rmtree(out, ignore_errors=True)
                    return self.send_status(500)
                sess["dir"] = out
        path = os.path.join(sess["dir"], name)
        if not os.path.exists(path):
            return self.send_status(404)
        return self.send_file(path, "application/vnd.apple.mpegurl" if name.endswith(".m3u8") else "video/mp2t")

    def part_path(self, part_id):
        fname = CAT.part_files.get(part_id)
        return os.path.join(MEDIA, fname) if fname else None

    def send_poster(self, rk, wide, w, h):
        if wide:
            w, h = max(w, h), min(w, h)
        key = (rk, w, h)
        data = STATE.posters.get(key)
        if data is None:
            data = poster_png(CAT.colors.get(rk, (40, 60, 50)), w, h, rk)
            STATE.posters[key] = data
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "max-age=86400")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)


def bif(frames, step):
    """Pictures packed the way Plex keeps video preview thumbnails: a header, an index of times and offsets, the pictures."""
    head = b"\x89BIF\r\n\x1a\n" + struct.pack("<III", 0, len(frames), step) + bytes(44)
    at = len(head) + 8 * (len(frames) + 1)
    index = b""
    for i, f in enumerate(frames):
        index += struct.pack("<II", i, at)
        at += len(f)
    return head + index + struct.pack("<II", 0xFFFFFFFF, at) + b"".join(frames)


def main():
    global CAT, STATE, PORT
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=32400)
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--convert-seconds", type=float, default=8.0)
    ap.add_argument("--pin-polls", type=int, default=2)
    a = ap.parse_args()
    PORT = a.port
    ensure_media()
    CAT = Catalogue()
    STATE = State(a.convert_seconds, a.pin_polls)
    srv = ThreadingHTTPServer((a.host, a.port), Handler)
    srv.daemon_threads = True
    print(f"mock plex on http://{a.host}:{a.port} (token {TOKEN})", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
