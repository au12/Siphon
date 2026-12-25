#!/usr/bin/env python3
"""Executable spec for Siphon's shared rules: playback checks, download plans and size estimates
(cases.json), keep-downloaded rules, the storage limit and download conditions (library-cases.json),
and custom themes and subtitle styles (style-cases.json).

Both apps implement these rules (Swift: SiphonCore, Kotlin: :core). Their test suites run every
case and must produce exactly the results stored in the case files, which this file computes.

    python3 spec/reference.py --check   # CI: fail if cases.json is out of date with these rules
    python3 spec/reference.py --write   # after a deliberate rule change: refresh cases.json

Rounding is always half away from zero (floor(x + 0.5) for the positive values used here), and
x^0.75 is computed as sqrt(x) * sqrt(sqrt(x)) so every language gets bit-identical results.
"""
import unicodedata
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def load(name):
    with open(os.path.join(HERE, name)) as f:
        return json.load(f)


SPEC = load("presets.json")


# ---------------------------------------------------------------- helpers

def rnd(x):
    return int(math.floor(x + 0.5))


def round100(x):
    return rnd(x / 100.0) * 100


def pow075(x):
    s = math.sqrt(x)
    return s * math.sqrt(s)


def eff(codec):
    return SPEC["efficiency"].get(codec, 1.0)


def bounds(codec, height):
    table = SPEC["bitrateBounds"]["hevc" if codec == "hevc" else "h264"]
    for h, lo, hi in table:
        if height <= h:
            return lo, hi
    return table[-1][1], table[-1][2]


def even(x):
    x = rnd(x)
    return x - (x % 2)


def fit(w, h, max_w, max_h):
    scale = min(1.0, max_w / w, max_h / h)
    return even(w * scale), even(h * scale)


def is_hdr(v):
    return bool(v) and v.get("hdr", "none") != "none"


def preset(pid):
    for p in SPEC["presets"]:
        if p["id"] == pid:
            return p
    raise KeyError(pid)


def default_audio(m):
    audio = m.get("audio") or []
    if not audio:
        return None
    for a in audio:
        if a.get("default"):
            return a
    return audio[0]


def audio_kbps(a):
    if a.get("bitrateKbps"):
        return a["bitrateKbps"]
    return SPEC["audioKbpsGuess"].get(a["codec"], 192)


def source_video_kbps(m):
    v = m.get("video") or {}
    if v.get("bitrateKbps"):
        return v["bitrateKbps"]
    audio = sum(audio_kbps(a) for a in m.get("audio") or [])
    if m.get("bitrateKbps"):
        return max(m["bitrateKbps"] - audio, 0)
    if m.get("sizeBytes") and m.get("durationMs"):
        total = m["sizeBytes"] * 8 / m["durationMs"]  # bytes*8 / ms == kbit/s
        return max(rnd(total) - audio, 0)
    return 0


def bytes_for(kbps, duration_ms):
    return rnd(kbps * duration_ms / 8 * SPEC["overhead"])


def accepts(lst, value):
    return "*" in lst or value in lst


# ---------------------------------------------------------------- compatibility

def hardware_decode(engine, v):
    why = []
    for d in engine["video"]:
        if d["codec"] != v["codec"] or not d.get("hardware"):
            continue
        if v["width"] > d["maxWidth"] or v["height"] > d["maxHeight"]:
            why.append("resolution")
            continue
        if v.get("bitDepth", 8) > d.get("maxBitDepth", 8):
            why.append("bit-depth")
            continue
        return True, []
    return False, why


def evaluate(m, caps, policy, engine):
    issues, notes = [], []
    if not accepts(engine["containers"], m["container"]):
        issues.append("container")
    decode = "none"
    v = m.get("video")
    if v:
        hw, why = hardware_decode(engine, v)
        if hw:
            decode = "hardware"
        elif accepts(engine["softwareVideo"], v["codec"]):
            decode = "software"
            pps = v["width"] * v["height"] * (v.get("frameRate") or 30)
            if pps > caps["softwareBudget"]:
                issues.append("software-too-heavy")
            elif policy.get("avoidSoftwareDecode"):
                issues.append("software-decode")
            else:
                notes.append("software-decode")
        else:
            issues.append("video-" + (why[0] if why else "codec"))
        hdr = v.get("hdr", "none")
        if hdr == "dolbyvision":
            prof = v.get("dvProfile")
            if prof in engine["dolbyVisionProfiles"]:
                pass
            elif v.get("dvCompat") in (1, 2, 4, 6) or prof in (7, 8):
                notes.append("dv-base-layer")
            else:
                issues.append("dolby-vision")
        if hdr != "none" and not caps["hdrDisplay"]:
            if engine["toneMapsHdr"]:
                notes.append("hdr-tonemapped")
            else:
                issues.append("hdr-needs-display")
    audio = m.get("audio") or []
    if audio:
        ok = [a for a in audio if accepts(engine["audio"], a["codec"])]
        if not ok:
            issues.append("audio-codec")
        elif default_audio(m) not in ok:
            notes.append("audio-alternate")
    for s in m.get("subtitles") or []:
        if (s.get("default") or s.get("forced")) and not accepts(engine["subtitles"], s["codec"]):
            notes.append("subtitle-unsupported")
            break
    return {"engine": engine["name"], "playable": not issues, "decode": decode, "issues": issues, "notes": notes}


def evaluate_all(m, caps, policy):
    return [evaluate(m, caps, policy, e) for e in caps["engines"]]


def choose_engine(verdicts, pref="auto"):
    by = {v["engine"]: v for v in verdicts}
    if pref in by and by[pref]["playable"]:
        return pref
    if pref == "auto":
        n = by.get("native")
        if n and n["playable"] and n["decode"] == "hardware" and "subtitle-unsupported" not in n["notes"]:
            return "native"
    if "mpv" in by and by["mpv"]["playable"]:
        return "mpv"
    for v in verdicts:
        if v["playable"]:
            return v["engine"]
    return "mpv" if "mpv" in by else verdicts[0]["engine"]


# ---------------------------------------------------------------- planning

def device_hw(caps, codec, bit_depth):
    for e in caps["engines"]:
        for d in e["video"]:
            if d["codec"] == codec and d.get("hardware") and d.get("maxBitDepth", 8) >= bit_depth:
                return True
    return False


def device_max_dims(caps, codec):
    best = None
    for e in caps["engines"]:
        for d in e["video"]:
            if d["codec"] == codec and d.get("hardware"):
                if best is None or d["maxWidth"] * d["maxHeight"] > best[0] * best[1]:
                    best = (d["maxWidth"], d["maxHeight"])
    return best or (1920, 1080)


def matched_kbps(src_kbps, src_codec, target, src_px, dst_px, height, clamp=True):
    val = src_kbps * eff(target) / eff(src_codec)
    if dst_px < src_px:
        val = val * pow075(dst_px / src_px)
    if clamp:
        lo, hi = bounds(target, height)
        val = min(max(val, lo), hi)
    return round100(val)


def original_plan(m, verdicts, policy, reasons, warning=False):
    return {"kind": "original", "bytes": m.get("sizeBytes") or 0, "exact": bool(m.get("sizeBytes")),
            "engine": choose_engine(verdicts, policy.get("engine", "auto")), "reasons": reasons, "warning": warning}


def remux_plan(m, caps, policy):
    """A lossless container change to MP4 so the native player (PiP, AirPlay) can take it."""
    native = next((e for e in caps["engines"] if e["name"] == "native"), None)
    if native is None or m["container"] in ("mp4", "mov", "m4v"):
        return None
    probe = dict(m, container="mp4", subtitles=[])
    verdict = evaluate(probe, caps, dict(policy, avoidSoftwareDecode=True), native)
    a = default_audio(m)
    if not verdict["playable"] or verdict["decode"] != "hardware" or a is None or not accepts(native["audio"], a["codec"]):
        return None
    v = m["video"]
    akbps = audio_kbps(a)
    vkbps = source_video_kbps(m)
    return {"kind": "remux", "container": "mp4", "videoCodec": v["codec"], "width": v["width"], "height": v["height"],
            "videoKbps": vkbps, "hdr": is_hdr(v), "audioCodec": a["codec"], "audioChannels": a.get("channels", 2),
            "audioKbps": akbps, "audioCopy": True, "bytes": bytes_for(vkbps + akbps, m["durationMs"]), "exact": False,
            "engine": "native", "reasons": ["remux-for-native"], "warning": False}


def audio_for_copy(m, caps):
    a = default_audio(m)
    if a is None:
        return {"codec": "aac", "channels": 2, "kbps": 0, "copy": False}
    decodable = any(accepts(e["audio"], a["codec"]) for e in caps["engines"])
    if decodable:
        return {"codec": a["codec"], "channels": a.get("channels", 2), "kbps": audio_kbps(a), "copy": True}
    return {"codec": "aac", "channels": 2, "kbps": SPEC["stereoKbps"]["aac"], "copy": False}


def convert_plan(m, target, w, h, kbps, hdr, audio, reasons):
    return {"kind": "convert", "container": "mkv", "videoCodec": target, "width": w, "height": h, "videoKbps": kbps,
            "hdr": hdr, "audioCodec": audio["codec"], "audioChannels": audio["channels"], "audioKbps": audio["kbps"],
            "audioCopy": audio["copy"], "bytes": bytes_for(kbps + audio["kbps"], m["durationMs"]), "exact": False,
            "engine": None, "reasons": reasons, "warning": False}


def matched_plan(m, caps, server):
    v = m["video"]
    src_hdr = is_hdr(v)
    want_10 = src_hdr and caps["hdrDisplay"]
    target = "hevc" if server.get("hevcEncoding") is not False and device_hw(caps, "hevc", 10 if want_10 else 8) else "h264"
    mw, mh = device_max_dims(caps, target)
    w, h = fit(v["width"], v["height"], mw, mh)
    keep_hdr = src_hdr and target == "hevc" and caps["hdrDisplay"]
    kbps = matched_kbps(source_video_kbps(m), v["codec"], target, v["width"] * v["height"], w * h, h)
    reasons = ["needs-conversion"]
    if keep_hdr:
        reasons.append("hdr-kept")
    elif src_hdr:
        reasons.append("hdr-to-sdr")
    if target == "hevc" and server.get("hevcEncoding") is None:
        reasons.append("hevc-unknown")
    return convert_plan(m, target, w, h, kbps, keep_hdr, audio_for_copy(m, caps), reasons)


def fits(m, p):
    v = m.get("video")
    if not v:
        return True
    if v["width"] > p["maxWidth"] or v["height"] > p["maxHeight"]:
        return False
    # By size, not by efficiency: the original only wins when its file is no bigger than the conversion.
    return source_video_kbps(m) <= p["videoKbps"] * SPEC["fitTolerance"]


def preset_plan(m, p, caps, server):
    v = m["video"]
    reasons = []
    target = p["videoCodec"]
    if target == "hevc" and server.get("hevcEncoding") is False:
        target = "h264"
        reasons.append("hevc-off")
    elif target == "hevc" and not device_hw(caps, "hevc", 10 if p["hdr"] else 8):
        target = "h264"
        reasons.append("hevc-unsupported")
    mw, mh = device_max_dims(caps, target)
    w, h = fit(v["width"], v["height"], min(p["maxWidth"], mw), min(p["maxHeight"], mh))
    src_hdr = is_hdr(v)
    keep_hdr = bool(p["hdr"]) and target == "hevc" and src_hdr and caps["hdrDisplay"]
    cap = p["videoKbps"] if target == p["videoCodec"] else round100(p["videoKbps"] * eff(target) / eff(p["videoCodec"]))
    equiv = matched_kbps(source_video_kbps(m), v["codec"], target, v["width"] * v["height"], w * h, h, clamp=False)
    lo, _ = bounds(target, h)
    kbps = max(min(cap, equiv), lo)
    if keep_hdr:
        reasons.append("hdr-kept")
    elif src_hdr:
        reasons.append("hdr-to-sdr")
    if target == "hevc" and server.get("hevcEncoding") is None:
        reasons.append("hevc-unknown")
    src_a = default_audio(m)
    channels = min(p["audioChannels"], (src_a or {}).get("channels", 2))
    akbps = p["audioKbps"] if channels == p["audioChannels"] else SPEC["stereoKbps"].get(p["audioCodec"], 192)
    audio = {"codec": p["audioCodec"], "channels": channels, "kbps": akbps, "copy": False}
    return convert_plan(m, target, w, h, kbps, keep_hdr, audio, reasons)


def plan(m, preset_id, caps, server, policy):
    verdicts = evaluate_all(m, caps, policy)
    plays = any(v["playable"] for v in verdicts)
    p = preset(preset_id)
    if not m.get("video"):
        return original_plan(m, verdicts, policy, ["no-video"])
    if p["kind"] == "original":
        if plays:
            if policy.get("preferNativeContainer"):
                r = remux_plan(m, caps, policy)
                if r and server.get("canConvert"):
                    return r
            return original_plan(m, verdicts, policy, ["plays-as-is"])
        if not server.get("canConvert"):
            return original_plan(m, verdicts, policy, ["no-conversion-available"], warning=True)
        return matched_plan(m, caps, server)
    if plays and fits(m, p):
        return original_plan(m, verdicts, policy, ["original-smaller"])
    if not server.get("canConvert"):
        return {"kind": "unavailable", "bytes": 0, "exact": False, "engine": None,
                "reasons": ["conversion-unavailable"], "warning": True}
    return preset_plan(m, p, caps, server)


# ---------------------------------------------------------------- Plex request

def plex_query(pl, rating_key, media_index, location):
    q = [["keys", f"/library/metadata/{rating_key}"], ["mediaIndex", str(media_index)], ["protocol", "http"],
         ["location", location], ["directPlay", "0"]]
    if pl["kind"] == "remux":
        q += [["directStream", "1"], ["directStreamAudio", "1"], ["subtitles", "embedded"]]
    else:
        q += [["directStream", "0"], ["directStreamAudio", "1" if pl["audioCopy"] else "0"],
              ["videoBitrate", str(pl["videoKbps"])], ["videoResolution", f'{pl["width"]}x{pl["height"]}'],
              ["audioChannelCount", str(pl["audioChannels"])], ["subtitles", "embedded"],
              ["advancedSubtitles", "text"], ["autoAdjustQuality", "0"]]
    return q


def profile_extra(pl):
    container = pl["container"]
    vcodecs = [pl["videoCodec"]]
    if pl["kind"] == "convert" and pl["videoCodec"] == "hevc":
        vcodecs.append("h264")
    acodecs = [pl["audioCodec"]]
    if "aac" not in acodecs:
        acodecs.append("aac")
    parts = [f"add-transcode-target(type=videoProfile&context=all&protocol=http&container={container}"
             f"&videoCodec={','.join(vcodecs)}&audioCodec={','.join(acodecs)}&replace=true)"]
    if "hevc" in vcodecs:
        depth = "10" if pl.get("hdr") else "8"
        parts.append("add-limitation(scope=videoTranscodeTarget&scopeName=hevc&scopeType=videoCodec&context=all"
                     f"&protocol=http&type=upperBound&name=video.bitDepth&value={depth})")
    if container == "mkv":
        parts.append("add-transcode-target-settings(type=videoProfile&context=all&protocol=http&CopyMatroskaAttachments=true)")
    return "+".join(parts)



# ---------------------------------------------------------------- keep-downloaded rules (v0.2)

DAY = 86400


def rule_plan(rule, episodes, records, now):
    """What a keep-downloaded rule wants: which episodes to add, which of its own downloads to remove.

    A rule keeps the next `limit` unwatched episodes of a show (0 = all of them), in season and
    episode order, skipping specials unless asked. Watched downloads it made are removed as the rule
    says. It never touches downloads it didn't make, never removes one that is playing, and never
    removes an unwatched download that is ready: a ready download only goes once it is watched.
    """
    eps = sorted(episodes, key=lambda e: (e["season"], e["episode"], e["ratingKey"]))
    if not rule.get("includeSpecials"):
        eps = [e for e in eps if e["season"] != 0]
    recs = {r["ratingKey"]: r for r in records}

    def watched(e):
        r = recs.get(e["ratingKey"])
        return r["watched"] if r is not None else e["watched"]

    unwatched = [e for e in eps if not watched(e)]
    limit = rule.get("limit") or 0
    wanted = unwatched[:limit] if limit > 0 else unwatched
    wanted_keys = {e["ratingKey"] for e in wanted}
    add = [e["ratingKey"] for e in wanted if e["ratingKey"] not in recs]
    remove = []
    policy = rule.get("removeWatched", "now")
    for r in sorted(records, key=lambda r: r["id"]):
        if r.get("ruleId") != rule["id"] or r.get("playing"):
            continue
        if r["watched"]:
            at = r.get("watchedAt")
            if policy == "now" or (policy == "day" and at is not None and now - at >= DAY):
                remove.append(r["id"])
        elif r["ratingKey"] not in wanted_keys and r["state"] != "ready":
            remove.append(r["id"])
    return {"add": add, "remove": remove}


# ---------------------------------------------------------------- storage limit (v0.2)

def storage_plan(settings, disk, adds, evictable):
    """Which new downloads fit, in order, and which watched downloads to remove to make room.

    `disk.usedBytes` is what Siphon's downloads already take, `pendingBytes` what queued downloads
    still have to bring. A download fits when the device keeps `keepFreeBytes` free and Siphon stays
    within `limitBytes` (if set, unless the add says `ignoreLimit`). With `makeRoom`, watched
    downloads in `evictable` are removed oldest-watched first, only as many as needed, and only when
    that is enough. The first download that doesn't fit stops the list, so nothing is skipped over.
    """
    limit = settings.get("limitBytes")
    keep = settings["keepFreeBytes"]
    free = disk["freeBytes"] - disk["pendingBytes"]
    used = disk["usedBytes"] + disk["pendingBytes"]
    pool = sorted(evictable, key=lambda e: (e.get("watchedAt") or 0, e["id"])) if settings.get("makeRoom") else []
    accept, evict = [], []
    for a in adds:
        short_disk = max(0, keep + a["bytes"] - free)
        short_limit = max(0, used + a["bytes"] - limit) if limit is not None and not a.get("ignoreLimit") else 0
        short = max(short_disk, short_limit)
        chosen, freed = [], 0
        for e in pool:
            if freed >= short:
                break
            chosen.append(e)
            freed += e["bytes"]
        if freed < short:
            return {"accept": accept, "evict": evict,
                    "blocked": {"id": a["id"], "shortBytes": short - freed,
                                "reason": "disk" if short_disk >= short_limit else "limit"}}
        for e in chosen:
            pool.remove(e)
            evict.append(e["id"])
            free += e["bytes"]
            used -= e["bytes"]
        accept.append(a["id"])
        free -= a["bytes"]
        used += a["bytes"]
    return {"accept": accept, "evict": evict, "blocked": None}


# ---------------------------------------------------------------- download conditions (v0.2)

def transfer_gate(settings, env, override=False):
    """Whether bytes may move now. `override` is the person's "download now" for one item."""
    if not env["online"]:
        return {"allowed": False, "reason": "offline"}
    if override:
        return {"allowed": True, "reason": None}
    if settings.get("wifiOnly"):
        if env.get("metered"):
            return {"allowed": False, "reason": "metered"}
        if env.get("constrained"):
            return {"allowed": False, "reason": "low-data"}
    if settings.get("chargingOnly") and not env.get("charging"):
        return {"allowed": False, "reason": "charging"}
    return {"allowed": True, "reason": None}


# ---------------------------------------------------------------- browsing the saved library

def fold(s):
    """Lower case without accents."""
    return "".join(c for c in unicodedata.normalize("NFKD", s) if unicodedata.category(c) != "Mn").lower()


def title_key(item):
    if item.get("titleSort"):
        return fold(item["titleSort"])
    f = fold(item["title"])
    for article in ("the ", "a ", "an "):
        if f.startswith(article) and len(f) > len(article):
            return f[len(article):]
    return f


def fully_watched(item):
    if item["type"] in ("show", "season"):
        total = item.get("leafCount") or 0
        return total > 0 and (item.get("viewedLeafCount") or 0) >= total
    return (item.get("viewCount") or 0) > 0


def browse(items, query, available):
    """A library screen's items in order, and where each letter starts (when sorted by title)."""
    words = fold(query.get("text") or "").split()
    out = []
    for it in items:
        if query.get("unwatched") and fully_watched(it):
            continue
        if query.get("downloaded") and it["ratingKey"] not in available:
            continue
        if query.get("genre") and query["genre"] not in it.get("genres", []):
            continue
        if not all(w in fold(it["title"]) for w in words):
            continue
        out.append(it)
    out.sort(key=lambda it: (title_key(it).encode(), it["ratingKey"].encode()))
    sort = query.get("sort") or "titleSort"
    if sort != "titleSort":
        field = sort.split(":")[0]

        def value(it):
            if field == "rating":
                return it["audienceRating"] if it.get("audienceRating") is not None else it.get("rating")
            return it.get(field)
        known = [it for it in out if value(it) is not None]
        known.sort(key=value, reverse=True)  # stable, so equal values stay in title order
        out = known + [it for it in out if value(it) is None]
    letters = {}
    if sort == "titleSort":
        for i, it in enumerate(out):
            k = title_key(it)[:1]
            letters.setdefault(k.upper() if "a" <= k <= "z" else "#", i)
    return {"keys": [it["ratingKey"] for it in out], "letters": [[k, v] for k, v in letters.items()]}


def run_library_case(case):
    if case["kind"] == "browse":
        return browse(case["items"], case["query"], case["available"])
    kind = case["kind"]
    if kind == "rule":
        return rule_plan(case["rule"], case["episodes"], case["records"], case["now"])
    if kind == "storage":
        return storage_plan(case["settings"], case["disk"], case["adds"], case["evictable"])
    if kind == "gate":
        return transfer_gate(case["settings"], case["env"], case.get("override", False))
    raise ValueError(kind)


# ---------------------------------------------------------------- custom themes (v0.2)

THEME_KEYS = ["bg", "surface", "surface2", "surface3", "line", "text", "text2", "text3",
              "accent", "accentLight", "accentDeep", "onAccent", "danger", "success"]
DARK_INK = (0x15, 0x12, 0x0A)
WHITE = (255, 255, 255)
BLACK = (0, 0, 0)


def parse_hex(h):
    if not isinstance(h, str):
        return None
    h = h.strip()
    if h.startswith("#"):
        h = h[1:]
    if len(h) != 6 or any(c not in "0123456789abcdefABCDEF" for c in h):
        return None
    v = int(h, 16)
    return ((v >> 16) & 255, (v >> 8) & 255, v & 255)


def to_hex(c):
    return "#%02X%02X%02X" % c


def mix(a, b, t):
    return tuple(rnd(a[i] + (b[i] - a[i]) * t) for i in range(3))


def channel_linear(c):
    x = c / 255.0
    return x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4


def luminance(c):
    return 0.2126 * channel_linear(c[0]) + 0.7152 * channel_linear(c[1]) + 0.0722 * channel_linear(c[2])


def contrast(a, b):
    la, lb = luminance(a), luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def round2(x):
    return rnd(x * 100) / 100.0


CONTRAST_MIN = [["text", 4.5], ["text2", 4.5], ["text3", 3.0], ["accent", 3.0], ["onAccent", 4.5]]


def theme_checks(colors):
    c = {k: parse_hex(v) for k, v in colors.items()}
    checks = {
        "text": round2(contrast(c["text"], c["bg"])),
        "text2": round2(contrast(c["text2"], c["bg"])),
        "text3": round2(contrast(c["text3"], c["bg"])),
        "accent": round2(contrast(c["accent"], c["bg"])),
        "onAccent": round2(contrast(c["onAccent"], c["accent"])),
    }
    warnings = [k for k, m in CONTRAST_MIN if checks[k] < m]
    return checks, warnings


def derive_theme(name, base):
    """A whole palette from four picked colours: background, surface, text and accent."""
    bg, surface, text, accent = (parse_hex(base[k]) for k in ("bg", "surface", "text", "accent"))
    light = luminance(bg) > 0.4
    on = DARK_INK if contrast(DARK_INK, accent) >= contrast(WHITE, accent) else WHITE
    colors = {
        "bg": bg, "surface": surface,
        "surface2": mix(surface, text, 0.04), "surface3": mix(surface, text, 0.08), "line": mix(surface, text, 0.14),
        "text": text, "text2": mix(text, bg, 0.30), "text3": mix(text, bg, 0.42),
        "accent": accent, "accentLight": mix(accent, WHITE, 0.45), "accentDeep": mix(accent, BLACK, 0.35),
        "onAccent": on,
        "danger": parse_hex("#B8442F") if light else parse_hex("#E8735F"),
        "success": parse_hex("#3E7D4C") if light else parse_hex("#8FC79A"),
    }
    return {"name": clean_name(name), "light": light, "colors": {k: to_hex(colors[k]) for k in THEME_KEYS}}


def clean_name(name):
    """Control characters dropped, spaces trimmed, at most 40 characters (Unicode code points)."""
    name = "".join(ch for ch in (name or "") if ord(ch) >= 32 and ord(ch) != 127).strip(" ")
    if len(name) > 40:
        name = name[:40].rstrip(" ")
    return name or "Custom"


def theme_json(theme):
    """The canonical compact form shared between devices: fixed key order, no spaces."""
    name = theme["name"].replace("\\", "\\\\").replace('"', '\\"')
    colors = ",".join('"%s":"%s"' % (k, theme["colors"][k]) for k in THEME_KEYS)
    return '{"siphonTheme":1,"name":"%s","colors":{%s}}' % (name, colors)


def theme_link(theme):
    import base64
    code = base64.urlsafe_b64encode(theme_json(theme).encode("utf-8")).decode("ascii").rstrip("=")
    return "siphon://theme/" + code


def parse_theme(text):
    """Reads a theme file or link. Missing shades are derived from the four base colours."""
    import base64
    import re
    text = text.strip()
    if text.startswith("siphon://theme/"):
        code = text[len("siphon://theme/"):]
        if not re.fullmatch(r"[A-Za-z0-9_-]+", code) or len(code) % 4 == 1:
            return {"error": "bad-link"}
        try:
            text = base64.urlsafe_b64decode(code + "=" * (-len(code) % 4)).decode("utf-8")
        except Exception:
            return {"error": "bad-link"}
    try:
        data = json.loads(text)
    except Exception:
        return {"error": "not-a-theme"}
    version = data.get("siphonTheme") if isinstance(data, dict) else None
    if type(version) is not int or version != 1 or not isinstance(data.get("colors"), dict):
        return {"error": "not-a-theme"}
    raw = data["colors"]
    if any(parse_hex(raw.get(k)) is None for k in ("bg", "surface", "text", "accent")):
        return {"error": "missing-colors"}
    name = data.get("name") if isinstance(data.get("name"), str) else ""
    theme = derive_theme(name, raw)
    for k in THEME_KEYS:
        v = parse_hex(raw.get(k))
        if v is not None:
            theme["colors"][k] = to_hex(v)
    theme["light"] = luminance(parse_hex(theme["colors"]["bg"])) > 0.4
    return theme


# ---------------------------------------------------------------- subtitle style (v0.2)

def alpha_hex(color, opacity):
    c = parse_hex(color)
    a = rnd(opacity * 255 / 100.0)
    return "#%02X%02X%02X%02X" % (a, c[0], c[1], c[2])


def scale_text(percent):
    return "%d.%02d" % (percent // 100, percent % 100)


def subtitle_mpv(style):
    """mpv options for a subtitle style, in the order they are set (mpv 0.39 or newer names)."""
    size = min(200, max(50, style.get("size", 100)))
    edge = style.get("edge", "outline")
    edge_color = style.get("edgeColor", "#000000")
    opts = [["sub-scale", scale_text(size)],
            ["sub-color", to_hex(parse_hex(style.get("color", "#FFFFFF")))],
            ["sub-bold", "yes" if style.get("bold") else "no"]]
    if edge == "box":
        opts += [["sub-border-style", "background-box"], ["sub-outline-size", "0"], ["sub-shadow-offset", "4"],
                 ["sub-back-color", alpha_hex(edge_color, min(100, max(0, style.get("boxOpacity", 75))))]]
    elif edge == "shadow":
        opts += [["sub-border-style", "outline-and-shadow"], ["sub-outline-size", "0"], ["sub-shadow-offset", "2"],
                 ["sub-back-color", alpha_hex(edge_color, 80)]]
    elif edge == "none":
        opts += [["sub-border-style", "outline-and-shadow"], ["sub-outline-size", "0"], ["sub-shadow-offset", "0"]]
    else:
        opts += [["sub-border-style", "outline-and-shadow"], ["sub-outline-size", "2.5"], ["sub-shadow-offset", "0"],
                 ["sub-outline-color", to_hex(parse_hex(edge_color))]]
    lift = min(10, max(0, style.get("lift", 0)))
    opts.append(["sub-margin-y", str(22 + lift * 16)])
    opts.append(["sub-ass-override", "force" if style.get("overrideStyled") else "scale"])
    return opts



# ---------------------------------------------------------------- subtitle files (v0.2)
# The built-in players draw sidecar subtitle files with Siphon's own overlay, so styling and timing
# work the same on every engine. These read SRT, WebVTT and (plainly) ASS/SSA.

import re as _re

_TIME = _re.compile(r"(?:([0-9]+):)?([0-9]{1,2}):([0-9]{1,2})[,.]([0-9]{1,3})")
_TAG = _re.compile(r"<[^>]*>")
_ASS_TAG = _re.compile(r"\{[^}]*\}")


def _ms(m):
    h = int(m.group(1) or 0)
    frac = (m.group(4) + "00")[:3]
    return ((h * 60 + int(m.group(2))) * 60 + int(m.group(3))) * 1000 + int(frac)


def _clean_text(lines):
    text = "\n".join(lines)
    text = _ASS_TAG.sub("", _TAG.sub("", text))
    text = (text.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&"))
    out = [ln.strip(" \t") for ln in text.split("\n")]
    return "\n".join(ln for ln in out if ln)


def _cues_srt_vtt(text):
    cues = []
    block = []
    for line in text.split("\n") + [""]:
        if line.strip(" \t") == "":
            if block:
                first = block[0].strip(" \t")
                if not (first.startswith("NOTE") or first.startswith("STYLE") or first.startswith("REGION") or first.startswith("WEBVTT")):
                    at = next((i for i, ln in enumerate(block) if "-->" in ln), None)
                    if at is not None:
                        left, right = block[at].split("-->", 1)
                        a = _TIME.search(left)
                        tokens = right.strip(" \t").split()
                        b = _TIME.match(tokens[0]) if tokens else None
                        if a and b:
                            start, end = _ms(a), _ms(b)
                            body = _clean_text(block[at + 1:])
                            if end > start and body:
                                cues.append([start, end, body])
                block = []
        else:
            block.append(line)
    return cues


def _cues_ass(text):
    cues = []
    fields = ["layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text"]
    in_events = False
    for line in text.split("\n"):
        t = line.strip(" \t")
        if t.startswith("["):
            in_events = t.lower() == "[events]"
            continue
        if not in_events:
            continue
        if t.lower().startswith("format:"):
            fields = [f.strip(" \t").lower() for f in t[7:].split(",")]
        elif t.lower().startswith("dialogue:"):
            parts = t[9:].split(",", len(fields) - 1)
            if len(parts) < len(fields) or "start" not in fields or "end" not in fields or "text" not in fields:
                continue
            a = _TIME.fullmatch(parts[fields.index("start")].strip(" \t"))
            b = _TIME.fullmatch(parts[fields.index("end")].strip(" \t"))
            if not a or not b:
                continue
            raw = parts[fields.index("text")].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
            body = _clean_text(raw.split("\n"))
            start, end = _ms(a), _ms(b)
            if end > start and body:
                cues.append([start, end, body])
    return cues


def parse_subtitles(text, fmt):
    """Cues [startMs, endMs, text] in time order, with formatting tags removed. `fmt` is the file's codec."""
    text = text.lstrip("\ufeff").replace("\r\n", "\n").replace("\r", "\n")
    cues = _cues_ass(text) if fmt in ("ass", "ssa") else _cues_srt_vtt(text)
    return sorted(cues, key=lambda c: (c[0], c[1]))


def active_text(cues, time_ms, delay_ms):
    """What shows at `time_ms` when subtitles are shifted by `delay_ms` (positive: later)."""
    t = time_ms - delay_ms
    return "\n".join(c[2] for c in cues if c[0] <= t < c[1])

def run_style_case(case):
    kind = case["kind"]
    if kind == "derive":
        t = derive_theme(case["themeName"], case["base"])
        checks, warnings = theme_checks(t["colors"])
        return {"theme": t, "checks": checks, "warnings": warnings, "json": theme_json(t), "link": theme_link(t)}
    if kind == "parse":
        t = parse_theme(case["text"])
        if "error" in t:
            return t
        return {"theme": t, "json": theme_json(t)}
    if kind == "subtitle":
        return {"mpv": subtitle_mpv(case["style"])}
    if kind == "cues":
        cues = parse_subtitles(case["text"], case["format"])
        return {"cues": cues, "at": [[t, d, active_text(cues, t, d)] for t, d in case.get("at", [])]}
    raise ValueError(kind)

# ---------------------------------------------------------------- cases

def run_case(case, devices, media):
    caps = devices[case["device"]]
    m = media[case["media"]]
    server = case.get("server", {"canConvert": True, "hevcEncoding": True})
    policy = case.get("policy", {})
    verdicts = evaluate_all(m, caps, policy)
    pl = plan(m, case["preset"], caps, server, policy)
    out = {"verdicts": verdicts, "plan": pl}
    if pl["kind"] in ("convert", "remux"):
        out["plexQuery"] = plex_query(pl, 1234, 0, "lan")
        out["profileExtra"] = profile_extra(pl)
    return out


# ---------------------------------------------------------------- streaming (v0.3)

LANGS = load("languages.json")


def stream_preset(qid):
    for p in SPEC["streaming"]:
        if p["id"] == qid:
            return p
    raise KeyError(qid)


def stream_total_kbps(m):
    a = default_audio(m)
    return source_video_kbps(m) + (audio_kbps(a) if a else 0)


def stream_plan(m, caps, policy, quality, network, hls_engine):
    """How to play a file without downloading it: the file itself, or Plex's transcoder at a bitrate (HLS)."""
    reasons = []
    qid = quality
    if quality == "auto":
        qid = SPEC["streamingAuto"][network]
        reasons.append("auto-" + network)
    verdicts = evaluate_all(m, caps, policy)
    engine = choose_engine(verdicts, policy.get("engine", "auto"))
    playable = any(v["playable"] for v in verdicts)
    v = m.get("video") or {}
    w, h = v.get("width", 0), v.get("height", 0)
    total = stream_total_kbps(m)
    if qid == "original":
        reasons.append("original" if playable else "original-unplayable")
        return {"kind": "direct", "engine": engine, "kbps": total, "width": w, "height": h, "reasons": reasons}
    p = stream_preset(qid)
    if not playable:
        reasons.append("unplayable")
    elif total <= p["videoKbps"] and h <= p["maxHeight"] and w <= p["maxWidth"]:
        reasons.append("fits")
        return {"kind": "direct", "engine": engine, "kbps": total, "width": w, "height": h, "reasons": reasons}
    else:
        reasons.append("over-bitrate" if total > p["videoKbps"] else "over-resolution")
    tw, th = fit(w, h, p["maxWidth"], p["maxHeight"]) if w and h else (0, 0)
    return {"kind": "transcode", "engine": hls_engine, "kbps": p["videoKbps"], "width": tw, "height": th, "reasons": reasons}


def stream_query(sp, rating_key, media_index, network, burn=False):
    """The transcoder request, less the per-session parts (offset, session) that clients add. `burn` draws the subtitle
    track picked on the server into the picture: the only way to see subtitles inside the file in a conversion."""
    return [["path", f"/library/metadata/{rating_key}"], ["mediaIndex", str(media_index)], ["partIndex", "0"],
            ["protocol", "hls"], ["fastSeek", "1"], ["directPlay", "0"], ["directStream", "1"],
            ["directStreamAudio", "1"], ["videoQuality", "100"], ["maxVideoBitrate", str(sp["kbps"])],
            ["videoResolution", f'{sp["width"]}x{sp["height"]}'], ["subtitles", "burn" if burn else "none"],
            ["location", "lan" if network == "lan" else "wan"], ["autoAdjustQuality", "0"]]


def stream_profile_extra(sp):
    """HLS in MPEG-TS: H.264 for the built-in player (AVPlayer can't take HEVC in TS), H.264 or HEVC for mpv."""
    vcodecs = "h264" if sp["engine"] == "native" else "h264,hevc"
    return ("add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts"
            f"&videoCodec={vcodecs}&audioCodec=aac,ac3,eac3&replace=true)")


# ---------------------------------------------------------------- languages and remembered tracks (v0.3)

def lang_key(code):
    """One spelling per language: ISO 639-2/T, three letters. 'en', 'eng' and 'EN' are the same; 'ger' is 'deu'."""
    if not code:
        return None
    c = code.strip().lower().replace("_", "-").split("-")[0]
    if not c:
        return None
    if c in LANGS["twoLetter"]:
        return LANGS["twoLetter"][c]
    return LANGS["bibliographic"].get(c, c)


def pick_tracks(streams, memory):
    """The audio and subtitle streams to start with: the person's last choice for this show, else the file's own."""
    audio = streams.get("audio") or []
    subs = streams.get("subtitles") or []
    mem = memory or {}
    chosen = None
    want = lang_key(mem.get("audioLanguage"))
    if want:
        same = [a for a in audio if lang_key(a.get("language")) == want]
        if same:
            chosen = next((a for a in same if a.get("default")), None)
            if chosen is None:
                best = same[0]
                for a in same[1:]:
                    if a.get("channels", 2) > best.get("channels", 2):
                        best = a
                chosen = best
    if chosen is None:
        chosen = (next((a for a in audio if a.get("selected")), None) or next((a for a in audio if a.get("default")), None)
                  or (audio[0] if audio else None))
    sub = None
    mode = mem.get("subtitleMode")
    if mode == "off":
        heard = lang_key(chosen.get("language")) if chosen else None
        sub = next((x for x in subs if x.get("forced") and heard and lang_key(x.get("language")) == heard), None)
    elif mode == "language":
        lang = lang_key(mem.get("subtitleLanguage"))
        same = [x for x in subs if lang and lang_key(x.get("language")) == lang]
        pool = [x for x in same if not x.get("forced")] or same
        if pool:
            sub = next((x for x in pool if x.get("text")), None) or pool[0]
    else:
        sub = next((x for x in subs if x.get("selected")), None)
    return {"audio": chosen["id"] if chosen else None, "subtitles": sub["id"] if sub else None}


# ---------------------------------------------------------------- synced lyrics (v0.3)

_LRC_TIME = _re.compile(r"\[([0-9]+):([0-9]{1,2})(?:[.:]([0-9]{1,3}))?\]")
_LRC_META = _re.compile(r"^\[([A-Za-z]+):(.*)\]$")
_LRC_WORD = _re.compile(r"<[0-9]+:[0-9]{1,2}(?:[.:][0-9]{1,3})?>")


def parse_lrc(text):
    """LRC lyrics: [mm:ss.xx] lines (several tags may share one line), [offset:±ms], word tags removed.
    Text without any time tag is returned as plain (unsynced) lyrics."""
    offset = 0
    synced, plain = [], []
    order = 0
    for raw in text.lstrip("\ufeff").replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        line = raw.strip(" \t")
        if not line:
            continue
        tags, pos = [], 0
        while True:
            m = _LRC_TIME.match(line, pos)
            if not m:
                break
            tags.append(m)
            pos = m.end()
        if tags:
            body = _LRC_WORD.sub("", line[pos:]).strip(" \t")
            for m in tags:
                frac = m.group(3) or "0"
                ms = int(m.group(1)) * 60000 + int(m.group(2)) * 1000 + int((frac + "00")[:3])
                synced.append([ms, order, body])
                order += 1
            continue
        meta = _LRC_META.match(line)
        if meta:
            if meta.group(1).lower() == "offset":
                v = meta.group(2).strip(" \t")
                if _re.fullmatch(r"[+-]?[0-9]+", v):
                    offset = int(v)
            continue
        plain.append(line)
    synced.sort(key=lambda x: (x[0], x[1]))
    lines = [[max(0, ms - offset), body] for ms, _, body in synced]
    return {"synced": lines, "plain": [] if lines else plain}


def lyric_index(lines, time_ms):
    """The line being sung at time_ms: the last one that has started, or -1 before the first."""
    found = -1
    for i, (ms, _) in enumerate(lines):
        if ms <= time_ms:
            found = i
        else:
            break
    return found


def run_client_case(case, devices, media):
    k = case["kind"]
    if k == "stream":
        m = media[case["media"]] if isinstance(case["media"], str) else case["media"]
        caps = devices[case["device"]]
        sp = stream_plan(m, caps, case.get("policy", {}), case["quality"], case["network"], case.get("hlsEngine", "mpv"))
        out = {"plan": sp}
        if sp["kind"] == "transcode":
            out["query"] = stream_query(sp, 1234, 0, case["network"], case.get("burn", False))
            out["profileExtra"] = stream_profile_extra(sp)
        return out
    if k == "lang":
        return {"keys": [lang_key(c) for c in case["codes"]]}
    if k == "tracks":
        return pick_tracks(case["streams"], case.get("memory"))
    if k == "lrc":
        parsed = parse_lrc(case["text"])
        out = {"lyrics": parsed}
        if "times" in case:
            out["index"] = [lyric_index(parsed["synced"], t) for t in case["times"]]
        return out
    raise ValueError(k)


def check_file(name, runner, mode):
    data = load(name)
    stale = []
    for case in data["cases"]:
        result = runner(case)
        if case.get("expect") != result:
            stale.append(case["name"])
            case["expect"] = result
    if mode == "--write":
        with open(os.path.join(HERE, name), "w") as f:
            json.dump(data, f, indent=2, ensure_ascii=False)
            f.write("\n")
        print(f"{name}: wrote {len(data['cases'])} cases ({len(stale)} changed)")
        return True
    if stale:
        print(f"{name} is out of date for: " + ", ".join(stale))
        return False
    print(f"{name}: all {len(data['cases'])} cases match")
    return True


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else "--check"
    devices, media = load("devices.json"), load("media.json")
    ok = check_file("cases.json", lambda c: run_case(c, devices, media), mode)
    ok = check_file("library-cases.json", run_library_case, mode) and ok
    ok = check_file("style-cases.json", run_style_case, mode) and ok
    ok = check_file("client-cases.json", lambda c: run_client_case(c, devices, media), mode) and ok
    if not ok:
        print("Run `python3 spec/reference.py --write` if the rule change is deliberate.")
        sys.exit(1)


if __name__ == "__main__":
    main()
