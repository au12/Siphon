#!/usr/bin/env python3
"""Executable spec for Siphon's playback checks, download plans and size estimates.

Both apps implement these rules (Swift: SiphonCore, Kotlin: :core). Their test suites run every
case in cases.json and must produce exactly the results stored there, which this file computes.

    python3 spec/reference.py --check   # CI: fail if cases.json is out of date with these rules
    python3 spec/reference.py --write   # after a deliberate rule change: refresh cases.json

Rounding is always half away from zero (floor(x + 0.5) for the positive values used here), and
x^0.75 is computed as sqrt(x) * sqrt(sqrt(x)) so every language gets bit-identical results.
"""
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


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else "--check"
    devices, media, cases = load("devices.json"), load("media.json"), load("cases.json")
    stale = []
    for case in cases["cases"]:
        result = run_case(case, devices, media)
        if case.get("expect") != result:
            stale.append(case["name"])
            case["expect"] = result
    if mode == "--write":
        with open(os.path.join(HERE, "cases.json"), "w") as f:
            json.dump(cases, f, indent=2)
            f.write("\n")
        print(f"wrote {len(cases['cases'])} cases ({len(stale)} changed)")
    else:
        if stale:
            print("cases.json is out of date for: " + ", ".join(stale))
            print("Run `python3 spec/reference.py --write` if the rule change is deliberate.")
            sys.exit(1)
        print(f"all {len(cases['cases'])} cases match")


if __name__ == "__main__":
    main()
