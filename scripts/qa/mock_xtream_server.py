#!/usr/bin/env python3
"""Mock Xtream Codes provider for MoPlayer QA on emulators.

Serves a deterministic library at the scale of a large real provider (about 13.5k live
channels, 21k films, 11k series, 243 categories, an XMLTV guide), generated posters,
logos and backdrops, playable live streams (a sliding HLS window and a continuous
MPEG-TS feed) and MP4 films with HTTP Range support. A few channels are dead on purpose
so error handling can be checked. Latency and bandwidth can be limited to mimic slow
providers and TV Wi-Fi.

Usage (emulator reaches the host through adb reverse):
    python3 scripts/qa/mock_xtream_server.py --port 18900
    adb -s emulator-5574 reverse tcp:18900 tcp:18900
    # In the app: Add Xtream source, URL http://127.0.0.1:18900, user qa, password qa

Requires ffmpeg (streams) and Pillow (images). Generated media is cached in
~/.cache/moplayer-mock-xtream. Binds to 127.0.0.1 only.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import math
import os
import random
import re
import shutil
import subprocess
import sys
import threading
import time
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

SEGMENT_SECONDS = 2
LIVE_WINDOW = 6

# ---------------------------------------------------------------------------- names

LIVE_REGIONS = ["AR", "UK", "US", "FR", "DE", "TR", "IN", "ES", "IT", "NL", "SE", "PT"]
LIVE_TOPICS = ["News", "Sports", "Movies", "Kids", "Documentary", "Music", "Entertainment",
               "Religious", "Series", "Local"]
ARABIC_LIVE_CATEGORIES = ["عربي | أخبار", "عربي | رياضة", "عربي | أفلام", "عربي | أطفال",
                          "عربي | مسلسلات", "عربي | منوعات", "عربي | ديني", "الخليج | محلي"]
CHANNEL_BRANDS = ["beIN Sports", "SSC", "MBC", "Rotana", "Al Jazeera", "Al Arabiya", "BBC One",
                  "Sky Sports", "Canal+", "TRT", "Nat Geo", "Discovery", "Cartoon Network",
                  "Spacetoon", "OSN", "Dubai TV", "Abu Dhabi", "Saudi TV", "Qatar TV", "CNN",
                  "Eurosport", "ESPN", "HBO", "Fox", "ZDF", "RTL", "TF1", "Rai", "TVE", "Show TV"]
ARABIC_CHANNELS = ["الجزيرة", "العربية", "إم بي سي", "روتانا سينما", "سبيستون", "الشرق",
                   "دبي الرياضية", "أبوظبي", "قناة السعودية", "الكأس"]
QUALITIES = ["HD", "FHD", "4K", "SD", "HEVC", ""]

VOD_GENRES = ["Action", "Drama", "Comedy", "Thriller", "Horror", "Sci-Fi", "Romance",
              "Animation", "Crime", "Adventure", "Family", "War", "History", "Mystery"]
VOD_CATEGORY_NAMES = ["Movies | {g} {y}", "4K | {g}", "Netflix | {g}", "Arabic Movies | {g}",
                      "أفلام | {g}", "Turkish | {g}", "Bollywood | {g}", "Kids | {g}"]
SERIES_CATEGORY_NAMES = ["Ramadan {y} | رمضان", "Turkish Series {y}", "Netflix Series",
                         "Arabic Series", "Kids Series", "Anime", "Documentary Series",
                         "مسلسلات خليجية", "Korean Drama", "HBO Series", "Apple TV+"]
TITLE_A = ["Silent", "Red", "Last", "Hidden", "Golden", "Broken", "Midnight", "Northern",
           "Lost", "Burning", "Distant", "Wild", "Secret", "Electric", "Frozen", "Crimson",
           "Endless", "Fallen", "Glass", "Iron", "Paper", "Quiet", "Velvet", "Winter"]
TITLE_B = ["Harbor", "Horizon", "Kingdom", "Signal", "Garden", "River", "Empire", "Shadow",
           "Station", "Promise", "Island", "Frontier", "Letter", "Orbit", "Valley", "Witness",
           "Archive", "Bridge", "Circle", "Desert", "Engine", "Mirror", "Theory", "Voyage"]
TITLE_ARABIC = ["رحلة إلى النجوم", "أحلام المدينة", "أضواء الليل", "بيت العائلة",
                "الطريق الطويل", "ظل الحكاية", "سر البحر", "ليالي القاهرة"]
PEOPLE = ["Lina Haddad", "Omar Saleh", "Emma Clarke", "Noah Becker", "Sara Nasser",
          "Yusuf Demir", "Chloe Martin", "Ahmed Karim", "Maya Rossi", "Daniel Price",
          "Leila Aziz", "Jonas Weber", "Nour El-Sayed", "Hannah Novak"]
PLOT_PARTS = [
    "A {role} returns to {place} after years away and finds the past waiting.",
    "When a {thing} goes missing, two strangers must trust each other to survive.",
    "In a city that never sleeps, a {role} uncovers a secret that changes everything.",
    "A family gathers in {place} for one last summer before everything changes.",
    "An unlikely team races against time to stop a {thing} from falling into the wrong hands.",
]
ROLES = ["detective", "pilot", "teacher", "journalist", "doctor", "musician", "chef", "engineer"]
PLACES = ["Alexandria", "Berlin", "Istanbul", "a small coastal town", "Dubai", "the mountains",
          "Marrakesh", "an island off Norway"]
THINGS = ["letter", "painting", "satellite", "child", "manuscript", "prototype", "ship", "key"]


class Library:
    """Deterministic catalogue plus pre-serialized JSON payloads."""

    def __init__(self, args: argparse.Namespace):
        self.args = args
        self.rnd = random.Random(args.seed)
        self.base = f"http://{args.public_host}:{args.port}"
        self.live_categories: list[dict] = []
        self.vod_categories: list[dict] = []
        self.series_categories: list[dict] = []
        self.live: list[dict] = []
        self.vod: list[dict] = []
        self.series: list[dict] = []
        self.vod_by_id: dict[int, dict] = {}
        self.series_by_id: dict[int, dict] = {}
        self.payload_cache: dict[str, bytes] = {}
        self.lock = threading.Lock()
        self._build()

    # Images are referenced by index; most items share a pool, a few have no artwork.
    def poster(self, i: int) -> str:
        return f"{self.base}/img/poster/{i % self.args.posters}.jpg"

    def backdrop(self, i: int) -> str:
        return f"{self.base}/img/backdrop/{i % self.args.backdrops}.jpg"

    def logo(self, i: int) -> str:
        return f"{self.base}/img/logo/{i % self.args.logos}.png"

    def title(self, r: random.Random) -> str:
        if r.random() < 0.08:
            return r.choice(TITLE_ARABIC)
        name = f"{r.choice(TITLE_A)} {r.choice(TITLE_B)}"
        if r.random() < 0.3:
            name = "The " + name
        return name

    def plot(self, r: random.Random) -> str:
        return " ".join(
            r.choice(PLOT_PARTS).format(role=r.choice(ROLES), place=r.choice(PLACES), thing=r.choice(THINGS))
            for _ in range(r.randint(1, 3))
        )

    def _build(self) -> None:
        a, r = self.args, self.rnd
        now = int(time.time())
        cid = 1
        for i in range(a.live_categories):
            if i < len(ARABIC_LIVE_CATEGORIES):
                name = ARABIC_LIVE_CATEGORIES[i]
            else:
                name = f"{LIVE_REGIONS[i % len(LIVE_REGIONS)]} | {LIVE_TOPICS[(i // len(LIVE_REGIONS)) % len(LIVE_TOPICS)]}"
                if i >= len(LIVE_REGIONS) * len(LIVE_TOPICS) // 2:
                    name += f" {1 + i // 60}"
            self.live_categories.append({"category_id": str(cid), "category_name": name, "parent_id": 0})
            cid += 1
        for i in range(a.vod_categories):
            pattern = VOD_CATEGORY_NAMES[i % len(VOD_CATEGORY_NAMES)]
            name = pattern.format(g=VOD_GENRES[i % len(VOD_GENRES)], y=2026 - (i // len(VOD_CATEGORY_NAMES)) % 8)
            self.vod_categories.append({"category_id": str(cid), "category_name": name, "parent_id": 0})
            cid += 1
        for i in range(a.series_categories):
            name = SERIES_CATEGORY_NAMES[i % len(SERIES_CATEGORY_NAMES)].format(y=2026 - i // len(SERIES_CATEGORY_NAMES))
            self.series_categories.append({"category_id": str(cid), "category_name": name, "parent_id": 0})
            cid += 1

        # Uneven category sizes, like real panels: a few huge groups, many small ones.
        def weighted_category(cats: list[dict], k: int) -> str:
            idx = int(len(cats) * (r.random() ** 1.6)) % len(cats)
            return cats[idx]["category_id"]

        for n in range(a.live):
            sid = 10_000 + n
            if r.random() < 0.07:
                name = r.choice(ARABIC_CHANNELS) + f" {1 + n % 9}"
            else:
                q = r.choice(QUALITIES)
                name = f"{r.choice(CHANNEL_BRANDS)} {1 + n % 12}{(' ' + q) if q else ''}"
            has_epg = n < a.epg_channels
            self.live.append({
                "num": n + 1, "name": name, "stream_type": "live", "stream_id": sid,
                "stream_icon": self.logo(n) if r.random() > 0.12 else "",
                "epg_channel_id": f"ch{sid}.qa" if has_epg else "",
                "added": str(now - r.randint(0, 400) * 86400), "is_adult": "0",
                "category_id": weighted_category(self.live_categories, n), "custom_sid": "",
                "tv_archive": 1 if n % 9 == 0 else 0, "direct_source": "",
                "tv_archive_duration": 3 if n % 9 == 0 else 0,
            })
        for n in range(a.vod):
            sid = 200_000 + n
            year = r.randint(1985, 2026)
            rating = round(r.uniform(4.0, 8.9), 1) if r.random() > 0.15 else 0
            item = {
                "num": n + 1, "name": f"{self.title(r)} ({year})", "stream_type": "movie", "stream_id": sid,
                "stream_icon": self.poster(n) if r.random() > 0.1 else "",
                "rating": str(rating) if rating else "", "rating_5based": round(rating / 2, 2),
                "added": str(now - r.randint(0, 900) * 3600), "is_adult": "0",
                "category_id": weighted_category(self.vod_categories, n),
                "container_extension": "mp4", "custom_sid": "", "direct_source": "",
            }
            self.vod.append(item)
            self.vod_by_id[sid] = item
        for n in range(a.series):
            sid = 500_000 + n
            year = r.randint(2005, 2026)
            rating = round(r.uniform(5.0, 9.2), 1) if r.random() > 0.2 else 0
            item = {
                "num": n + 1, "name": self.title(r), "series_id": sid,
                "cover": self.poster(n * 7 + 3) if r.random() > 0.1 else "",
                "plot": self.plot(r), "cast": ", ".join(r.sample(PEOPLE, 3)),
                "director": r.choice(PEOPLE), "genre": ", ".join(r.sample(VOD_GENRES, 2)),
                "releaseDate": f"{year}-{r.randint(1, 12):02d}-{r.randint(1, 28):02d}",
                "last_modified": str(now - r.randint(0, 900) * 3600),
                "rating": str(rating) if rating else "", "rating_5based": round(rating / 2, 2),
                "backdrop_path": [self.backdrop(n)] if r.random() > 0.3 else [],
                "youtube_trailer": "", "tmdb_id": 100_000 + n,
                "category_id": weighted_category(self.series_categories, n),
            }
            self.series.append(item)
            self.series_by_id[sid] = item

    def json_payload(self, key: str, builder) -> bytes:
        with self.lock:
            cached = self.payload_cache.get(key)
        if cached is None:
            cached = json.dumps(builder(), ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            with self.lock:
                self.payload_cache[key] = cached
        return cached

    def vod_info(self, vod_id: int) -> dict:
        item = self.vod_by_id.get(vod_id)
        if item is None:
            return {"info": [], "movie_data": []}
        r = random.Random(vod_id)
        secs = r.randint(80, 170) * 60
        name = item["name"]
        year = re.search(r"\((\d{4})\)", name)
        return {
            "info": {
                "movie_image": item["stream_icon"], "tmdb_id": vod_id, "name": name, "o_name": name,
                "plot": self.plot(r), "cast": ", ".join(r.sample(PEOPLE, 4)), "director": r.choice(PEOPLE),
                "genre": ", ".join(r.sample(VOD_GENRES, 2)),
                "releasedate": f"{year.group(1) if year else 2020}-0{r.randint(1, 9)}-1{r.randint(0, 9)}",
                "duration_secs": secs, "duration": f"{secs // 3600:02d}:{secs % 3600 // 60:02d}:00",
                "video": {"codec_name": "h264", "width": 1920, "height": 1080},
                "audio": {"codec_name": "aac", "channels": 6 if vod_id % 3 == 0 else 2, "sample_rate": "48000"},
                "bitrate": 4500, "rating": item["rating"],
                "backdrop_path": [self.backdrop(vod_id)] if vod_id % 4 else [],
                "youtube_trailer": "", "country": r.choice(["US", "EG", "TR", "GB", "FR", "AE"]),
            },
            "movie_data": {
                "stream_id": vod_id, "name": name, "added": item["added"], "category_id": item["category_id"],
                "container_extension": "mp4", "custom_sid": "", "direct_source": "",
            },
        }

    def series_info(self, series_id: int) -> dict:
        item = self.series_by_id.get(series_id)
        if item is None:
            return {"seasons": [], "info": {}, "episodes": {}}
        r = random.Random(series_id)
        seasons, episodes = [], {}
        episode_id = series_id * 100
        for s in range(1, r.randint(1, 5) + 1):
            count = r.randint(6, 30)
            seasons.append({"season_number": s, "name": f"Season {s}", "episode_count": count,
                            "cover": item["cover"], "cover_big": item["cover"]})
            eps = []
            for e in range(1, count + 1):
                episode_id += 1
                secs = r.randint(22, 60) * 60
                eps.append({
                    "id": str(episode_id), "episode_num": e, "title": f"{item['name']} S{s:02d}E{e:02d}",
                    "container_extension": "mp4",
                    "info": {"movie_image": self.backdrop(episode_id) if e % 3 else "", "plot": self.plot(r),
                             "releasedate": item["releaseDate"], "duration_secs": secs,
                             "duration": f"{secs // 3600:02d}:{secs % 3600 // 60:02d}:00", "bitrate": 3000,
                             "rating": round(r.uniform(5.5, 9.0), 1)},
                    "custom_sid": "", "added": item["last_modified"], "season": s, "direct_source": "",
                })
            episodes[str(s)] = eps
        info = {k: item.get(k) for k in ("name", "cover", "plot", "cast", "director", "genre", "releaseDate",
                                          "last_modified", "rating", "rating_5based", "backdrop_path",
                                          "youtube_trailer", "tmdb_id", "category_id")}
        info["release_date"] = item["releaseDate"]
        return {"seasons": seasons, "info": info, "episodes": episodes}


# ---------------------------------------------------------------------------- media

def ensure_media(cache: Path, args: argparse.Namespace) -> None:
    cache.mkdir(parents=True, exist_ok=True)
    stamp = cache / "media-v2.ok"
    if stamp.exists():
        return
    if shutil.which("ffmpeg") is None:
        sys.exit("ffmpeg is required to generate the QA streams")
    print("Generating QA media (first run only)...", flush=True)
    variants = [("v0", "testsrc2", "hue=h=0"), ("v1", "testsrc2", "hue=h=120"), ("v2", "testsrc2", "hue=h=240")]
    for name, source, tint in variants:
        out = cache / "hls" / name
        out.mkdir(parents=True, exist_ok=True)
        subprocess.run([
            "ffmpeg", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", f"{source}=size=1280x720:rate=25,{tint}",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
            "-t", "60", "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-force_key_frames", f"expr:gte(t,n_forced*{SEGMENT_SECONDS})", "-b:v", "1800k",
            "-c:a", "aac", "-b:a", "96k", "-f", "hls", "-hls_time", str(SEGMENT_SECONDS),
            "-hls_list_size", "0", "-hls_segment_filename", str(out / "seg_%03d.ts"), str(out / "index.m3u8"),
        ], check=True)
    subprocess.run([
        "ffmpeg", "-loglevel", "error", "-y",
        "-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=25",
        "-f", "lavfi", "-i", "sine=frequency=330:sample_rate=48000",
        "-t", "180", "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-b:v", "2000k",
        "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", str(cache / "film.mp4"),
    ], check=True)
    make_images(cache, args)
    stamp.write_text("ok")


def make_images(cache: Path, args: argparse.Namespace) -> None:
    from PIL import Image, ImageDraw, ImageFont

    def font(size: int):
        for candidate in ("/usr/share/fonts/dejavu-sans-fonts/DejaVuSans-Bold.ttf",
                          "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                          "/usr/share/fonts/google-noto/NotoSans-Bold.ttf"):
            if os.path.exists(candidate):
                return ImageFont.truetype(candidate, size)
        return ImageFont.load_default()

    palette = [((30, 58, 95), (11, 20, 36)), ((92, 46, 42), (31, 15, 13)), ((20, 80, 74), (7, 32, 29)),
               ((59, 42, 92), (18, 12, 34)), ((74, 58, 28), (26, 20, 8)), ((43, 61, 107), (14, 20, 40))]
    r = random.Random(7)

    def gradient(w: int, h: int, top, bottom) -> "Image.Image":
        img = Image.new("RGB", (w, h))
        px = ImageDraw.Draw(img)
        for y in range(h):
            t = y / max(1, h - 1)
            px.line([(0, y), (w, y)], fill=tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)))
        return img

    (cache / "img" / "poster").mkdir(parents=True, exist_ok=True)
    for i in range(args.posters):
        top, bottom = palette[i % len(palette)]
        img = gradient(400, 600, tuple(min(255, c + r.randint(0, 40)) for c in top), bottom)
        d = ImageDraw.Draw(img)
        d.ellipse([r.randint(40, 220), r.randint(60, 200), r.randint(260, 380), r.randint(260, 420)],
                  fill=tuple(min(255, c + 60) for c in top))
        d.polygon([(0, 600), (0, r.randint(380, 470)), (r.randint(120, 260), r.randint(300, 420)),
                   (400, r.randint(400, 480)), (400, 600)], fill=tuple(max(0, c - 10) for c in bottom))
        title = f"{TITLE_A[i % len(TITLE_A)]}\n{TITLE_B[(i * 7) % len(TITLE_B)]}".upper()
        d.multiline_text((28, 470), title, font=font(34), fill=(255, 255, 255), spacing=6)
        d.text((28, 40), f"QA {i:03d}", font=font(18), fill=(255, 255, 255))
        img.save(cache / "img" / "poster" / f"{i}.jpg", quality=82)
    (cache / "img" / "backdrop").mkdir(parents=True, exist_ok=True)
    for i in range(args.backdrops):
        top, bottom = palette[(i + 2) % len(palette)]
        img = gradient(1280, 720, top, bottom)
        d = ImageDraw.Draw(img)
        for k in range(5):
            x = r.randint(-100, 1200)
            d.ellipse([x, r.randint(80, 400), x + r.randint(200, 500), r.randint(450, 760)],
                      fill=tuple(min(255, c + 25 + 8 * k) for c in top))
        d.text((60, 600), f"BACKDROP {i:02d}", font=font(40), fill=(255, 255, 255))
        img.save(cache / "img" / "backdrop" / f"{i}.jpg", quality=80)
    (cache / "img" / "logo").mkdir(parents=True, exist_ok=True)
    for i in range(args.logos):
        img = Image.new("RGBA", (256, 256), (0, 0, 0, 0))
        d = ImageDraw.Draw(img)
        top, _ = palette[i % len(palette)]
        d.rounded_rectangle([16, 56, 240, 200], radius=36, fill=tuple(min(255, c + 70) for c in top) + (255,))
        label = CHANNEL_BRANDS[i % len(CHANNEL_BRANDS)].split()[0][:6].upper()
        d.text((128, 128), label, font=font(42), fill=(255, 255, 255, 255), anchor="mm")
        img.save(cache / "img" / "logo" / f"{i}.png")


# ---------------------------------------------------------------------------- http

class Handler(BaseHTTPRequestHandler):
    server_version = "MoPlayerMockXtream/1.0"
    protocol_version = "HTTP/1.1"
    library: Library
    cache: Path
    args: argparse.Namespace

    def log_message(self, fmt: str, *values) -> None:  # one compact line per request
        if self.args.verbose:
            sys.stderr.write("%s %s\n" % (self.log_date_time_string(), fmt % values))

    # Latency and bandwidth limits make slow providers reproducible.
    def _delay(self) -> None:
        if self.args.latency_ms > 0:
            time.sleep(self.args.latency_ms / 1000.0)

    def _send(self, status: int, body: bytes, content_type: str, extra: dict | None = None) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command == "HEAD":
            return
        limit = self.args.bandwidth_kbps * 1024 // 8
        if limit <= 0:
            self.wfile.write(body)
            return
        chunk = max(4096, limit // 10)
        for i in range(0, len(body), chunk):
            self.wfile.write(body[i:i + chunk])
            time.sleep(len(body[i:i + chunk]) / limit)

    def _json(self, payload: bytes) -> None:
        self._send(200, payload, "application/json; charset=utf-8")

    def _not_found(self) -> None:
        self._send(404, b"not found", "text/plain")

    def _authorized(self, user: str | None, password: str | None) -> bool:
        return user == self.args.user and password == self.args.password

    def do_HEAD(self) -> None:
        self.do_GET()

    def do_GET(self) -> None:  # noqa: C901 - one dispatcher keeps the protocol readable
        try:
            url = urlparse(self.path)
            q = {k: v[0] for k, v in parse_qs(url.query).items()}
            path = url.path
            if path in ("/player_api.php", "/panel_api.php"):
                self._delay()
                return self._player_api(q)
            if path == "/xmltv.php":
                self._delay()
                return self._xmltv(q)
            if path == "/get.php":
                self._delay()
                return self._m3u(q)
            m = re.match(r"^/img/(poster|backdrop|logo)/(\d+)\.(jpg|png)$", path)
            if m:
                file = self.cache / "img" / m.group(1) / f"{m.group(2)}.{m.group(3)}"
                if not file.exists():
                    return self._not_found()
                return self._send(200, file.read_bytes(), "image/png" if m.group(3) == "png" else "image/jpeg",
                                  {"Cache-Control": "public, max-age=86400"})
            m = re.match(r"^/hls/(v\d)/(seg_\d{3}\.ts)$", path)
            if m:
                file = self.cache / "hls" / m.group(1) / m.group(2)
                return self._send(200, file.read_bytes(), "video/mp2t") if file.exists() else self._not_found()
            m = re.match(r"^/live/([^/]+)/([^/]+)/(\d+)(?:\.(m3u8|ts))?$", path)
            if m:
                return self._live(m.group(1), m.group(2), int(m.group(3)), m.group(4) or "ts")
            m = re.match(r"^/(movie|series)/([^/]+)/([^/]+)/(\d+)\.(\w+)$", path)
            if m:
                if not self._authorized(m.group(2), m.group(3)):
                    return self._send(403, b"forbidden", "text/plain")
                return self._file_with_range(self.cache / "film.mp4", "video/mp4")
            return self._not_found()
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _player_api(self, q: dict) -> None:
        lib = self.library
        if not self._authorized(q.get("username"), q.get("password")):
            return self._json(b'{"user_info":{"auth":0}}')
        action = q.get("action")
        cat = q.get("category_id")
        if not action:
            now = int(time.time())
            payload = {
                "user_info": {"username": self.args.user, "password": self.args.password, "message": "",
                              "auth": 1, "status": "Active", "exp_date": str(now + 180 * 86400), "is_trial": "0",
                              "active_cons": "0", "created_at": str(now - 400 * 86400), "max_connections": "2",
                              "allowed_output_formats": self.args.formats.split(",")},
                "server_info": {"url": self.args.public_host, "port": str(self.args.port), "https_port": "",
                                "server_protocol": "http", "rtmp_port": "", "timezone": "Europe/Berlin",
                                "timestamp_now": now,
                                "time_now": datetime.now().strftime("%Y-%m-%d %H:%M:%S")},
            }
            return self._json(json.dumps(payload).encode())
        if action == "get_live_categories":
            return self._json(lib.json_payload(action, lambda: lib.live_categories))
        if action == "get_vod_categories":
            return self._json(lib.json_payload(action, lambda: lib.vod_categories))
        if action == "get_series_categories":
            return self._json(lib.json_payload(action, lambda: lib.series_categories))
        if action == "get_live_streams":
            return self._json(lib.json_payload(f"{action}:{cat}", lambda: [x for x in lib.live if not cat or x["category_id"] == cat]))
        if self.args.catalog_by_category and not cat and action in ("get_vod_streams", "get_series"):
            return self._send(503, b'{"error":"Use category_id"}', "application/json")
        if action == "get_vod_streams":
            return self._json(lib.json_payload(f"{action}:{cat}", lambda: [x for x in lib.vod if not cat or x["category_id"] == cat]))
        if action == "get_series":
            return self._json(lib.json_payload(f"{action}:{cat}", lambda: [x for x in lib.series if not cat or x["category_id"] == cat]))
        if action == "get_vod_info":
            return self._json(json.dumps(lib.vod_info(int(q.get("vod_id", "0") or 0)), ensure_ascii=False).encode())
        if action == "get_series_info":
            return self._json(json.dumps(lib.series_info(int(q.get("series_id", "0") or 0)), ensure_ascii=False).encode())
        if action in ("get_short_epg", "get_simple_data_table"):
            sid = int(q.get("stream_id", "0") or 0)
            limit = int(q.get("limit", "4") or 4) if action == "get_short_epg" else 48
            return self._json(json.dumps({"epg_listings": short_epg(sid, limit)}).encode())
        return self._json(b"[]")

    def _xmltv(self, q: dict) -> None:
        if not self._authorized(q.get("username"), q.get("password")):
            return self._send(403, b"forbidden", "text/plain")
        self.send_response(200)
        self.send_header("Content-Type", "application/xml; charset=utf-8")
        self.send_header("Connection", "close")
        self.end_headers()
        if self.command == "HEAD":
            return
        out = io.StringIO()
        out.write('<?xml version="1.0" encoding="UTF-8"?>\n<tv generator-info-name="moplayer-mock-xtream">\n')
        channels = [x for x in self.library.live if x["epg_channel_id"]]
        for ch in channels:
            out.write(f'<channel id="{ch["epg_channel_id"]}"><display-name>{escape(ch["name"])}</display-name></channel>\n')
        self.wfile.write(out.getvalue().encode())
        start = (datetime.now(timezone.utc) - timedelta(hours=6)).replace(minute=0, second=0, microsecond=0)
        for ch in channels:
            buf = io.StringIO()
            r = random.Random(ch["stream_id"])
            t = start
            end = start + timedelta(hours=self.args.epg_hours)
            while t < end:
                length = timedelta(minutes=r.choice([30, 45, 60, 90, 120]))
                buf.write(f'<programme start="{t:%Y%m%d%H%M%S} +0000" stop="{t + length:%Y%m%d%H%M%S} +0000" '
                          f'channel="{ch["epg_channel_id"]}"><title>{escape(programme_title(r))}</title>'
                          f'<desc>{escape(programme_desc(r))}</desc></programme>\n')
                t += length
            self.wfile.write(buf.getvalue().encode())
        self.wfile.write(b"</tv>\n")
        self.close_connection = True

    def _m3u(self, q: dict) -> None:
        if not self._authorized(q.get("username"), q.get("password")):
            return self._send(403, b"forbidden", "text/plain")
        lib, base = self.library, self.library.base
        cats = {c["category_id"]: c["category_name"] for c in lib.live_categories + lib.vod_categories}
        lines = ["#EXTM3U"]
        for ch in lib.live:
            lines.append(f'#EXTINF:-1 tvg-id="{ch["epg_channel_id"]}" tvg-name="{ch["name"]}" tvg-logo="{ch["stream_icon"]}" '
                         f'group-title="{cats.get(ch["category_id"], "Live")}",{ch["name"]}')
            lines.append(f"{base}/live/{self.args.user}/{self.args.password}/{ch['stream_id']}.ts")
        for v in lib.vod:
            lines.append(f'#EXTINF:-1 tvg-name="{v["name"]}" tvg-logo="{v["stream_icon"]}" group-title="{cats.get(v["category_id"], "Movies")}",{v["name"]}')
            lines.append(f"{base}/movie/{self.args.user}/{self.args.password}/{v['stream_id']}.mp4")
        self._send(200, ("\n".join(lines) + "\n").encode("utf-8"), "audio/x-mpegurl")

    def _live(self, user: str, password: str, stream_id: int, ext: str) -> None:
        if not self._authorized(user, password):
            return self._send(403, b"forbidden", "text/plain")
        if stream_id % self.args.dead_every == 0:  # offline channel, as real providers have
            return self._send(404, b"stream offline", "text/plain")
        variant = f"v{stream_id % 3}"
        segments = sorted((self.cache / "hls" / variant).glob("seg_*.ts"))
        if not segments:
            return self._not_found()
        n = len(segments)
        if ext == "m3u8":
            now_seq = int(time.time()) // SEGMENT_SECONDS
            first = now_seq - LIVE_WINDOW
            if self.args.hls_jump_every > 0:
                # What a late playlist refresh looks like to a player: the window has moved past
                # the last segment it knew. LibVLC 3.6+ asserts on this gap and aborts the app.
                first += (now_seq // self.args.hls_jump_every) * (LIVE_WINDOW + 2)
            lines = ["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-TARGETDURATION:{SEGMENT_SECONDS}",
                     f"#EXT-X-MEDIA-SEQUENCE:{first}", f"#EXT-X-DISCONTINUITY-SEQUENCE:{first // n}"]
            for i in range(LIVE_WINDOW):
                seq = first + i
                if seq % n == 0 and i > 0:
                    lines.append("#EXT-X-DISCONTINUITY")
                lines.append(f"#EXTINF:{SEGMENT_SECONDS:.3f},")
                lines.append(f"/hls/{variant}/seg_{seq % n:03d}.ts")
            return self._send(200, ("\n".join(lines) + "\n").encode(), "application/vnd.apple.mpegurl",
                              {"Cache-Control": "no-cache"})
        # Continuous MPEG-TS: loop the segments in real time until the client disconnects.
        self.send_response(200)
        self.send_header("Content-Type", "video/mp2t")
        self.send_header("Connection", "close")
        self.end_headers()
        if self.command == "HEAD":
            return
        start = time.time()
        k = int(start) // SEGMENT_SECONDS
        sent = 0
        while True:
            self.wfile.write(segments[k % n].read_bytes())
            self.wfile.flush()
            k += 1
            sent += 1
            ahead = start + (sent - 2) * SEGMENT_SECONDS - time.time()  # keep ~2 segments buffered
            if ahead > 0:
                time.sleep(ahead)

    def _file_with_range(self, file: Path, content_type: str) -> None:
        size = file.stat().st_size
        rng = self.headers.get("Range")
        start, end = 0, size - 1
        status = 200
        if rng:
            m = re.match(r"bytes=(\d*)-(\d*)", rng)
            if m:
                if m.group(1):
                    start = int(m.group(1))
                    end = int(m.group(2)) if m.group(2) else size - 1
                elif m.group(2):
                    start = max(0, size - int(m.group(2)))
                status = 206
        if start >= size:
            self.send_response(416)
            self.send_header("Content-Range", f"bytes */{size}")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        end = min(end, size - 1)
        length = end - start + 1
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(length))
        if status == 206:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if self.command == "HEAD":
            return
        with file.open("rb") as f:
            f.seek(start)
            remaining = length
            while remaining > 0:
                chunk = f.read(min(256 * 1024, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)


def escape(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


PROGRAMMES = ["Evening News", "Match Day Live", "World Football", "Movie Night", "Kids Club",
              "Morning Show", "Documentary: Oceans", "Talk of the Town", "Classic Cinema",
              "نشرة الأخبار", "برنامج الصباح", "مباراة مباشرة", "سهرة الأفلام"]


def programme_title(r: random.Random) -> str:
    return r.choice(PROGRAMMES)


def programme_desc(r: random.Random) -> str:
    return r.choice(["Live coverage and analysis.", "A story about courage and family.",
                     "Highlights, interviews and the best moments.", "تغطية مباشرة وتحليل."])


def short_epg(stream_id: int, limit: int) -> list[dict]:
    r = random.Random(stream_id)
    now = datetime.now(timezone.utc).replace(second=0, microsecond=0)
    t = now - timedelta(minutes=r.randint(5, 50))
    out = []
    for i in range(limit):
        length = timedelta(minutes=r.choice([30, 45, 60, 90]))
        title, desc = programme_title(r), programme_desc(r)
        out.append({
            "id": str(stream_id * 100 + i), "epg_id": str(stream_id),
            "title": base64.b64encode(title.encode()).decode(), "lang": "en",
            "start": t.strftime("%Y-%m-%d %H:%M:%S"), "end": (t + length).strftime("%Y-%m-%d %H:%M:%S"),
            "description": base64.b64encode(desc.encode()).decode(), "channel_id": f"ch{stream_id}.qa",
            "start_timestamp": int(t.timestamp()), "stop_timestamp": int((t + length).timestamp()),
        })
        t += length
    return out


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--port", type=int, default=18900)
    p.add_argument("--public-host", default="127.0.0.1", help="host written into stream and image URLs")
    p.add_argument("--user", default="qa")
    p.add_argument("--password", default="qa")
    p.add_argument("--live", type=int, default=13500)
    p.add_argument("--vod", type=int, default=21000)
    p.add_argument("--series", type=int, default=11000)
    p.add_argument("--live-categories", type=int, default=120)
    p.add_argument("--vod-categories", type=int, default=90)
    p.add_argument("--series-categories", type=int, default=33)
    p.add_argument("--epg-channels", type=int, default=6000, help="channels with XMLTV guide data")
    p.add_argument("--epg-hours", type=int, default=36)
    p.add_argument("--posters", type=int, default=360)
    p.add_argument("--backdrops", type=int, default=40)
    p.add_argument("--logos", type=int, default=160)
    p.add_argument("--catalog-by-category", action="store_true",
                   help="reject bulk film/series requests so the client must stream category responses")
    p.add_argument("--formats", default="m3u8,ts,rtmp", help="allowed_output_formats, comma separated")
    p.add_argument("--dead-every", type=int, default=37, help="every Nth live channel answers 404")
    p.add_argument("--hls-jump-every", type=int, default=0,
                   help="every N segments the live HLS window jumps ahead, like a late refresh (0 = off)")
    p.add_argument("--latency-ms", type=int, default=150, help="added before every API response")
    p.add_argument("--bandwidth-kbps", type=int, default=0, help="limit API/image throughput, 0 = unlimited")
    p.add_argument("--seed", type=int, default=2026)
    p.add_argument("--cache-dir", default=str(Path.home() / ".cache" / "moplayer-mock-xtream"))
    p.add_argument("--verbose", action="store_true")
    args = p.parse_args()

    cache = Path(args.cache_dir)
    ensure_media(cache, args)
    started = time.time()
    lib = Library(args)
    Handler.library, Handler.cache, Handler.args = lib, cache, args
    print(f"Library: {len(lib.live)} live / {len(lib.vod)} films / {len(lib.series)} series, "
          f"{len(lib.live_categories) + len(lib.vod_categories) + len(lib.series_categories)} categories "
          f"(built in {time.time() - started:.1f}s)", flush=True)
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    server.daemon_threads = True
    print(f"Mock Xtream ready on http://127.0.0.1:{args.port}  user={args.user} password={args.password}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
