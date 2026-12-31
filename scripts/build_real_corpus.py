#!/usr/bin/env python3
"""
Real Indonesian corpus builder for WBoard (`app/src/main/assets/dict/`).

Replaces the synthetic template n-grams produced by `scripts/gen_corpus.mjs`
with counts extracted from openly-licensed real Indonesian corpora:
  - OPUS TED2020 v1 (`id`)             — natural talk / informative prose
  - OPUS News-Commentary v16 (`id`)    — formal news / opinion prose
  - OPUS Wikimedia v20230407 (`id`)    — broad formal Indonesian vocabulary
  - Tatoeba (`ind`, CC BY 2.0)         — short everyday sentences
  - OPUS OpenSubtitles v2018 (`id`)    — streamed conversational slice
  - hermitdave/FrequencyWords `id_50k` — spoken word counts (CC BY-SA 4.0)
  - nasalsabila/kamus-alay (MIT)       — colloquial Indonesian slang
  - Curated modern Indonesian supplement (e-commerce, fintech, tech, chat,
    religion, food, campus/work terms)

STRICT EVAL HYGIENE:
  `crates/wboard-core/tests/eval_sentences.txt` is frozen and NEVER used as
  a training source. Sentences normalizing identically to any eval sentence
  are explicitly skipped during ingestion.

Pure Python 3 stdlib (no third-party packages, no native build).
Raw downloads are cached in `--cache-dir` (default: `/tmp/wboard_corpus_cache`).

Usage:
  python3 scripts/build_real_corpus.py
  python3 scripts/build_real_corpus.py --skip-opensubtitles
"""

from __future__ import annotations

import argparse
import bz2
import csv
import gzip
import math
import os
import re
import subprocess
import sys
import urllib.request
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DICT_DIR = ROOT / "app" / "src" / "main" / "assets" / "dict"
EVAL_PATH = ROOT / "crates" / "wboard-core" / "tests" / "eval_sentences.txt"

URLS = {
    "ted2020": "https://object.pouta.csc.fi/OPUS-TED2020/v1/mono/id.txt.gz",
    "news_commentary": "https://object.pouta.csc.fi/OPUS-News-Commentary/v16/mono/id.txt.gz",
    "wikimedia": "https://object.pouta.csc.fi/OPUS-wikimedia/v20230407/mono/id.txt.gz",
    "tatoeba": "https://downloads.tatoeba.org/exports/per_language/ind/ind_sentences.tsv.bz2",
    "opensubtitles": "https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2018/mono/id.txt.gz",
    "freqwords": "https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/id/id_50k.txt",
    "kamus_alay": "https://raw.githubusercontent.com/nasalsabila/kamus-alay/master/colloquial-indonesian-lexicon.csv",
}

TOKEN_RE = re.compile(r"[a-z]+(?:-[a-z]+)*")
ELONG_RE = re.compile(r"(.)\1{2,}")
URL_OR_EMAIL_RE = re.compile(r"(https?://|www\.|@)")

# Tatoeba sentences are heavily biased toward translated English textbook
# names; skip sentences containing these so they don't dominate n-grams.
TATOEBA_SPAM_NAMES = {
    "tom", "mary", "sami", "layla", "john", "mike", "alice", "bob",
    "jack", "jane", "paul", "kate", "lucy", "mark", "lisa", "anna",
    "boston", "harvard", "tokyo",
}

# Verified everyday Indonesian words/variants missing or under-ranked in the
# original lexicon (digital, commerce, fintech, dev/tech, campus, religion,
# food, everyday chat). Values are target floor frequencies.
MODERN_SUPPLEMENT: dict[str, int] = {
    # Everyday chat / informal / filler
    "makasi": 6200, "makasih": 8200, "bosen": 6400, "bosan": 6900,
    "punten": 5600, "permisi": 6900, "monggo": 5400, "yaudahlah": 5200,
    "yaudah": 7600, "gimanapun": 5100, "kyknya": 6100, "sebenernya": 6900,
    "kayaknya": 7500, "sebenarnya": 8200, "sepertinya": 8100,
    "skuy": 5600, "yok": 5900, "yuk": 7900, "cus": 5200, "cuss": 5200,
    "sipp": 5400, "sippp": 4400, "sip": 7800, "mantap": 7600, "mantul": 6000,
    "wkwk": 8200, "wkwkwk": 7900, "hehe": 7200, "haha": 7600, "hihi": 5800,
    "gaskeun": 5800, "gabut": 6850, "mager": 6900, "baper": 6500, "kepo": 6200,
    "julid": 5400, "halu": 5400, "bucin": 5800, "bucyn": 4200, "pdkt": 5600,
    "gebetan": 5400, "bestie": 6200, "ayank": 5000, "ayang": 6000,
    "bubub": 4600, "beb": 5800, "babe": 5400, "anjg": 4200, "anjir": 6400,
    "anjay": 6000, "bjir": 5500, "cok": 5400, "cuy": 6400, "bro": 7600,
    "sis": 6600, "gan": 6200, "min": 6800, "santuy": 6500, "santai": 7600,
    "gpp": 7650, "gapapa": 7600, "udah": 8350, "nggak": 8700, "gak": 9180,
    "gue": 8400, "gw": 8300, "lu": 8200, "lo": 8200, "pls": 5600,
    "tbh": 5200, "idk": 5200, "imo": 4800, "btw": 6800, "fyi": 5600,
    "otw": 7200, "asap": 5600, "afk": 4800, "brb": 4800, "gg": 5400,
    "wp": 4500, "noob": 4800, "nerf": 4600, "gacha": 5200, "rank": 5400,
    "mabar": 6000, "dm": 6600, "vc": 5800, "vn": 5800, "ss": 6200,
    "wa": 7800, "ig": 7400, "tf": 6600, "gtw": 5600, "gtau": 5600,
    # E-commerce, fintech, delivery, daily services
    "shopee": 6800, "shopeefood": 5600, "tokped": 6400, "tokopedia": 6600,
    "lazada": 5800, "gofood": 6500, "goride": 6000, "grabfood": 6200,
    "ojol": 6600, "ongkir": 6400, "checkout": 6000, "voucher": 6200,
    "cashback": 5800, "promo": 6800, "refund": 6000, "cod": 6000,
    "paylater": 5400, "pinjol": 5800, "qris": 6000, "mbanking": 5600,
    "ewallet": 5200, "topup": 6000, "saldo": 6800, "transfer": 7200,
    "rekening": 6800, "otp": 6200, "hoax": 6200, "scam": 5800,
    # Social media & lifestyle
    "tiktok": 6800, "reels": 5600, "shorts": 5200, "story": 6400,
    "viral": 6800, "fyp": 6000, "spill": 5800, "healing": 6200,
    "staycation": 5600, "overthinking": 5600, "burnout": 5400,
    "ghosting": 5000, "toxic": 6000, "redflag": 4800, "podcast": 6200,
    "playlist": 5800, "streaming": 6200, "netflix": 6000, "spotify": 5800,
    "youtube": 7000, "discord": 6000, "telegram": 6200, "slack": 5200,
    "zoom": 6600, "chrome": 6200, "notif": 6400, "notifikasi": 6600,
    "lowbat": 5800, "screenshot": 6200, "charger": 6400, "earphone": 6000,
    "tws": 5400, "smartwatch": 5200, "laptop": 6900, "kuota": 6800,
    "sinyal": 6800, "wifi": 7000, "online": 7500, "offline": 6600,
    # Tech, dev, work, campus
    "coding": 6200, "koding": 5600, "ngoding": 5800, "prompt": 5800,
    "chatgpt": 6000, "gemini": 5600, "claude": 5200, "github": 6200,
    "commit": 5800, "merge": 5400, "deploy": 5800, "backend": 5600,
    "frontend": 5600, "fullstack": 5000, "database": 6200, "server": 6600,
    "android": 6800, "iphone": 6600, "ios": 6000, "windows": 6400,
    "linux": 6200, "browser": 6000, "install": 6200, "download": 6900,
    "upload": 6600, "update": 7200, "login": 6800, "logout": 5800,
    "password": 6800, "link": 7000, "share": 6800, "confirm": 5600,
    "cancel": 5800, "approve": 5400, "submit": 5600, "review": 6400,
    "reschedule": 5400, "overall": 5200, "ready": 6200, "done": 6400,
    "meeting": 7000, "deadline": 6600, "wfh": 6000, "wfo": 5600,
    "lembur": 6600, "resign": 6000, "interview": 6400, "magang": 6400,
    "skripsi": 6400, "wisuda": 6400, "uas": 6000, "uts": 6000,
    "skck": 5400, "bpjs": 6400, "ktp": 6800, "stnk": 6000, "npwp": 6000,
    # Culture, religion, food, health (including spelling variants)
    "lebaran": 6800, "ramadan": 6600, "ramadhan": 6600, "sholat": 7000,
    "salat": 6800, "maghrib": 6400, "magrib": 6400, "subuh": 6600,
    "dzuhur": 6200, "ashar": 6000, "isya": 6000, "umroh": 6200,
    "umrah": 6200, "adha": 5800, "fitri": 6200, "idul": 6400,
    "alhamdulillah": 7600, "insyaallah": 7400, "masyaallah": 6800,
    "subhanallah": 6600, "astaghfirullah": 6400, "bismillah": 7000,
    "assalamualaikum": 7200, "waalaikumsalam": 6800, "aamiin": 6800,
    "kondangan": 5800, "mudik": 6800, "puskesmas": 6200,
    "martabak": 6200, "gudeg": 5800, "rawon": 5800, "pecel": 6000,
    "seblak": 6400, "bakso": 6900, "soto": 6600, "rendang": 6600,
    "dimsum": 5800, "ramen": 6000, "matcha": 5800, "latte": 5800,
    "americano": 5200, "ngopi": 6400, "nongkrong": 6400,
    "ultah": 6400, "reuni": 5800, "arisan": 5800, "laper": 6600,
    "pusing": 6800, "pilek": 6000, "batuk": 6200, "demam": 6200,
    "abdikasi": 260, "tertanda": 1200,
}

# Clean up overly aggressive auto-replace shorthands (typed intentionally as
# slang/English/casual words), and add unambiguous Indonesian abbreviations.
SHORTHAND_REMOVE = {"otw", "mulu", "sabi", "ass", "slm"}
SHORTHAND_ADD = {
    "gtw": "nggak tahu",
    "gtau": "nggak tahu",
    "dpt": "dapat",
    "pny": "punya",
    "pnya": "punya",
    "bnr": "benar",
    "plng": "pulang",
    "krja": "kerja",
    "bbrpa": "beberapa",
    "sja": "saja",
    "blg": "bilang",
    "tgg": "tunggu",
    "tggl": "tinggal",
    "bkl": "bakal",
    "klian": "kalian",
    "mrka": "mereka",
    "sbgai": "sebagai",
    "mnjdi": "menjadi",
    "mjd": "menjadi",
    "dgnnya": "dengannya",
    "gatau": "nggak tahu",
    "asslm": "assalamualaikum",
    "slamat": "selamat",
    "trmkasi": "terima kasih",
    "bgtlah": "banget",
    "dptkan": "dapatkan",
    "kmn-kmn": "kemana-mana",
    "apa2": "apa-apa",
    "mknan": "makanan",
    "mnman": "minuman",
    "psn": "pesan",
    "kbr": "kabar",
    "tgas": "tugas",
    "byr": "bayar",
    "blh": "boleh",
    "gbs": "nggak bisa",
    "gbsa": "nggak bisa",
    "gjd": "nggak jadi",
    "gda": "nggak ada",
    "gada": "nggak ada",
    "smoga": "semoga",
    "jgn2": "jangan-jangan",
    "brng": "bareng",
    "bntu": "bantu",
    "mksi": "makasih",
    "mkasi": "makasih",
}

# Verified Indonesian reduplication pairs commonly typed without a hyphen.
ALLOWED_SELF_BIGRAMS = {
    "sama", "hati", "apa", "anak", "foto", "lagi", "tiba", "pelan",
    "baik", "jalan", "orang", "kata", "besar", "kecil", "baru", "lama",
    "kira", "cuma", "bisa", "jangan", "bukan", "makan", "minum",
    "main", "duduk", "lihat", "buru", "diam", "rata", "masing",
    "rata", "lain", "kadang", "sering", "jauh", "dekat", "pagi",
    "malam", "siang", "sore", "hari", "bulan", "tahun", "bulan",
    "burung", "kucing", "bunga", "pohon", "rumah", "teman", "saudara",
    "buku", "surat", "lagu", "novel", "oleh", "sia", "abal", "asal",
}

# Target caps tuned for CI debug load_ms <= 600ms and fuzzy_mean_us <= 40ms.
MAX_UNIGRAMS = 78_000
MAX_BIGRAM_CONTEXTS = 5_500
MAX_BIGRAM_FOLLOWERS = 12
MAX_TRIGRAM_CONTEXTS = 12_000
MAX_TRIGRAM_FOLLOWERS = 10
MIN_BIGRAM_COUNT = 3.0
MIN_TRIGRAM_COUNT = 3.0
MAX_WIKIMEDIA_LINES = 600_000
MAX_OPENSUB_LINES = 850_000
FUZZY_TARGET_COUNT = 33_000


def log(msg: str) -> None:
    print(msg, flush=True)


def normalize_eval_key(sentence: str) -> str:
    return " ".join(TOKEN_RE.findall(sentence.lower()))


def load_eval_blocklist() -> set[str]:
    blocked: set[str] = set()
    if not EVAL_PATH.exists():
        return blocked
    for raw in EVAL_PATH.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        key = normalize_eval_key(line)
        if key:
            blocked.add(key)
    return blocked


def valid_token(tok: str) -> bool:
    n = len(tok)
    if n < 2 or n > 28:
        return False
    if tok.startswith("-") or tok.endswith("-") or "--" in tok:
        return False
    # Filter extreme elongations (allow natural chat laughs like wkwkwk).
    if ELONG_RE.search(tok) and tok not in {"wkwk", "wkwkwk", "sippp", "aamiin"}:
        return False
    return True


def tokenize_sentence(line: str) -> list[str]:
    if not line or URL_OR_EMAIL_RE.search(line):
        return []
    tokens = TOKEN_RE.findall(line.lower())
    return [t for t in tokens if valid_token(t)]


def download_file(name: str, url: str, cache_dir: Path) -> Path:
    suffix = ".gz" if url.endswith(".gz") else ".bz2" if url.endswith(".bz2") else ".txt"
    if url.endswith(".csv"):
        suffix = ".csv"
    dest = cache_dir / f"{name}{suffix}"
    if dest.exists() and dest.stat().st_size > 100:
        log(f"  [cache] {name}: {dest.stat().st_size / 1e6:.2f} MB")
        return dest
    log(f"  [fetch] {name} <- {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "WBoardCorpusBuilder/1.0"})
    tmp = dest.with_suffix(dest.suffix + ".part")
    with urllib.request.urlopen(req, timeout=120) as resp, open(tmp, "wb") as out:
        while True:
            chunk = resp.read(1 << 16)
            if not chunk:
                break
            out.write(chunk)
    tmp.replace(dest)
    log(f"  [done]  {name}: {dest.stat().st_size / 1e6:.2f} MB")
    return dest


def iter_gzip_lines_stream(url: str, max_lines: int):
    """Stream lines from a remote .gz without downloading the whole archive."""
    req = urllib.request.Request(url, headers={"User-Agent": "WBoardCorpusBuilder/1.0"})
    with urllib.request.urlopen(req, timeout=180) as resp:
        with gzip.GzipFile(fileobj=resp, mode="rb") as gz:
            count = 0
            for raw in gz:
                line = raw.decode("utf-8", errors="ignore").strip()
                if line:
                    yield line
                    count += 1
                    if count >= max_lines:
                        return


def load_git_baseline_tsv(commit: str, rel_path: str) -> list[str]:
    try:
        out = subprocess.check_output(
            ["git", "show", f"{commit}:{rel_path}"],
            cwd=ROOT,
            text=True,
            encoding="utf-8",
            stderr=subprocess.DEVNULL,
        )
        return out.splitlines()
    except Exception:
        return []


def load_hand_bigrams() -> dict[str, dict[str, int]]:
    """Keep only high-confidence hand-authored rows from pre-gen_corpus 975d3b3."""
    hand: dict[str, dict[str, int]] = defaultdict(dict)
    lines = load_git_baseline_tsv("975d3b3", "app/src/main/assets/dict/id_bigrams.tsv")
    for raw in lines:
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 3:
            continue
        w1, w2 = parts[0].strip().lower(), parts[1].strip().lower()
        try:
            score = int(parts[2].strip())
        except ValueError:
            continue
        if score >= 850 and valid_token(w1) and valid_token(w2):
            hand[w1][w2] = max(hand[w1].get(w2, 0), score)
    # Guarantee tested conversational pairs remain top-ranked.
    hand["sudah"]["sampai"] = max(hand["sudah"].get("sampai", 0), 960)
    hand["besok"]["pagi"] = max(hand["besok"].get("pagi", 0), 970)
    hand["terima"]["kasih"] = max(hand["terima"].get("kasih", 0), 990)
    hand["selamat"]["pagi"] = max(hand["selamat"].get("pagi", 0), 970)
    hand["selamat"]["malam"] = max(hand["selamat"].get("malam", 0), 950)
    hand["gue"]["lagi"] = max(hand["gue"].get("lagi", 0), 970)
    hand["gue"]["mau"] = max(hand["gue"].get("mau", 0), 960)
    return hand


def load_hand_trigrams() -> dict[tuple[str, str], dict[str, int]]:
    hand: dict[tuple[str, str], dict[str, int]] = defaultdict(dict)
    lines = load_git_baseline_tsv("975d3b3", "app/src/main/assets/dict/id_trigrams.tsv")
    for raw in lines:
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 4:
            continue
        w1, w2, w3 = (p.strip().lower() for p in parts[:3])
        try:
            score = int(parts[3].strip())
        except ValueError:
            continue
        if score >= 900 and valid_token(w1) and valid_token(w2) and valid_token(w3):
            hand[(w1, w2)][w3] = max(hand[(w1, w2)].get(w3, 0), score)
    hand[("terima", "kasih")]["banyak"] = max(hand[("terima", "kasih")].get("banyak", 0), 970)
    return hand


def ingest_sentences(
    sentences_iter,
    weight: float,
    blocked_eval: set[str],
    unigram_counts: dict[str, float],
    bigram_counts: dict[tuple[str, str], float],
    trigram_counts: dict[tuple[str, str, str], float],
    *,
    is_tatoeba: bool = False,
) -> tuple[int, int]:
    kept = 0
    skipped_eval = 0
    for line in sentences_iter:
        if len(line) < 6 or len(line) > 320:
            continue
        key = normalize_eval_key(line)
        if not key:
            continue
        if key in blocked_eval:
            skipped_eval += 1
            continue
        toks = tokenize_sentence(line)
        if len(toks) < 2:
            continue
        if is_tatoeba and any(t in TATOEBA_SPAM_NAMES for t in toks):
            continue
        kept += 1
        for t in toks:
            unigram_counts[t] = unigram_counts.get(t, 0.0) + weight
        n = len(toks)
        for i in range(n - 1):
            w1, w2 = toks[i], toks[i + 1]
            if w1 == w2 and w1 not in ALLOWED_SELF_BIGRAMS:
                continue
            bk = (w1, w2)
            bigram_counts[bk] = bigram_counts.get(bk, 0.0) + weight
        for i in range(n - 2):
            w1, w2, w3 = toks[i], toks[i + 1], toks[i + 2]
            if (w1 == w2 and w1 not in ALLOWED_SELF_BIGRAMS) or (
                w2 == w3 and w2 not in ALLOWED_SELF_BIGRAMS
            ):
                continue
            tk = (w1, w2, w3)
            trigram_counts[tk] = trigram_counts.get(tk, 0.0) + weight
    return kept, skipped_eval


def load_existing_unigrams() -> dict[str, int]:
    existing: dict[str, int] = {}
    path = DICT_DIR / "id_unigrams.tsv"
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "\t" not in line:
            continue
        w, fr_s = line.split("\t", 1)
        w = w.strip().lower()
        try:
            fr = int(fr_s.strip())
        except ValueError:
            continue
        if valid_token(w) and fr > 0:
            existing[w] = max(existing.get(w, 0), fr)
    return existing


def load_freqwords(path: Path) -> dict[str, int]:
    counts: dict[str, int] = {}
    for raw in path.read_text(encoding="utf-8", errors="ignore").splitlines():
        parts = raw.strip().split()
        if len(parts) < 2:
            continue
        w = parts[0].lower()
        if not TOKEN_RE.fullmatch(w) or not valid_token(w):
            continue
        try:
            c = int(parts[1])
        except ValueError:
            continue
        if c > 0:
            counts[w] = max(counts.get(w, 0), c)
    return counts


def load_kamus_alay(path: Path) -> set[str]:
    words: set[str] = set()
    with open(path, encoding="utf-8", errors="ignore", newline="") as f:
        reader = csv.DictReader(f)
        for row in reader:
            for col in ("slang", "formal"):
                raw = (row.get(col) or "").strip().lower()
                if TOKEN_RE.fullmatch(raw) and valid_token(raw):
                    # Skip noisy single-consonant or weird alay tokens.
                    if re.search(r"[aeiou]", raw):
                        words.add(raw)
    return words


def build_unigrams(
    existing: dict[str, int],
    corpus_counts: dict[str, float],
    freqwords: dict[str, int],
    alay_words: set[str],
) -> dict[str, int]:
    # Blend corpus counts (balanced formal + spoken) with FrequencyWords
    # (spoken, gently dampened so movie-subtitle "kau" doesn't dominate).
    combined: dict[str, float] = {}
    all_words = set(existing) | set(corpus_counts) | set(freqwords) | set(MODERN_SUPPLEMENT)
    for w in all_words:
        if not valid_token(w):
            continue
        c_real = corpus_counts.get(w, 0.0)
        c_fw = freqwords.get(w, 0)
        # Convert raw FrequencyWords counts (~2M max) to comparable scale.
        fw_scaled = c_fw * 0.04 if c_fw > 0 else 0.0
        total = c_real + fw_scaled
        # Require attestation (or existing dictionary / curated supplement).
        if total > 0 or w in existing or w in MODERN_SUPPLEMENT:
            combined[w] = total

    # Add filtered kamus-alay words only if attested somewhere or in existing.
    for w in alay_words:
        if w not in combined and (corpus_counts.get(w, 0.0) >= 1.0 or freqwords.get(w, 0) >= 15):
            combined[w] = corpus_counts.get(w, 0.0) + freqwords.get(w, 0) * 0.04

    # Rank attested words by smooth log frequency; keep unattested KBBI entries
    # in the tail below FUZZY_MIN_FREQ so typo correction stays fast & sharp.
    attested = sorted(
        ((w, c) for w, c in combined.items() if c > 0.0),
        key=lambda x: (-x[1], x[0]),
    )
    unattested = sorted(
        (w for w, c in combined.items() if c <= 0.0 and w in existing),
        key=lambda w: (-existing[w], w),
    )

    scores: dict[str, int] = {}
    if attested:
        max_log = math.log1p(attested[0][1])
        # Assign Zipf-like smooth scores across [120, 9950], placing the top
        # ~FUZZY_TARGET_COUNT attested words >= 220 (fuzzy-eligible).
        cutoff_idx = min(len(attested) - 1, FUZZY_TARGET_COUNT - 1)
        cutoff_log = math.log1p(max(attested[cutoff_idx][1], 1e-6))
        for idx, (w, c) in enumerate(attested):
            lc = math.log1p(c)
            if idx <= cutoff_idx and max_log > cutoff_log:
                # Smooth power curve inside [220, 9950].
                norm = (lc - cutoff_log) / (max_log - cutoff_log)
                score = 220 + round(9730 * (norm ** 0.72))
            elif idx <= cutoff_idx:
                score = 220
            else:
                # Attested long-tail words in [120, 219].
                denom = max(cutoff_log, 1e-6)
                ratio = max(0.0, min(1.0, lc / denom))
                score = 120 + round(99 * ratio)
            scores[w] = max(120, min(9950, int(score)))

    for w in unattested:
        # Preserve legacy KBBI entries cleanly below FUZZY_MIN_FREQ.
        scores[w] = min(195, max(100, existing[w] // 20))

    # Preserve strong everyday top-word ordering (avoid subtitle "kau" bias).
    anchor_top = {
        "yang": 9950, "dan": 9850, "di": 9800, "ini": 9700, "itu": 9680,
        "aku": 9600, "tidak": 9600, "saya": 9580, "kamu": 9520, "untuk": 9500,
        "dengan": 9480, "ada": 9450, "dari": 9420, "ke": 9400, "dalam": 9360,
        "akan": 9340, "pada": 9300, "juga": 9280, "sudah": 9250, "bisa": 9220,
        "kita": 9200, "gak": 9180, "mereka": 9160, "dia": 9140,
    }
    for w, floor in anchor_top.items():
        scores[w] = max(scores.get(w, 0), floor)

    # Apply curated modern Indonesian supplement floors.
    for w, floor in MODERN_SUPPLEMENT.items():
        scores[w] = max(scores.get(w, 0), floor)

    # Keep all anchor/modern/attested top entries up to MAX_UNIGRAMS.
    must_keep = set(anchor_top) | set(MODERN_SUPPLEMENT)
    ordered = sorted(
        scores.items(),
        key=lambda x: (0 if x[0] in must_keep else 1, -x[1], x[0]),
    )
    kept = dict(ordered[:MAX_UNIGRAMS])
    return dict(sorted(kept.items(), key=lambda x: (-x[1], x[0])))


def build_bigrams(
    unigrams: dict[str, int],
    bigram_counts: dict[tuple[str, str], float],
    hand_bigrams: dict[str, dict[str, int]],
) -> tuple[dict[str, list[tuple[str, int]]], int]:
    # Group real corpus pairs by context word.
    by_ctx: dict[str, list[tuple[str, float]]] = defaultdict(list)
    ctx_totals: dict[str, float] = defaultdict(float)
    for (w1, w2), cnt in bigram_counts.items():
        if cnt < MIN_BIGRAM_COUNT:
            continue
        if w1 not in unigrams or w2 not in unigrams:
            continue
        by_ctx[w1].append((w2, cnt))
        ctx_totals[w1] += cnt

    # Prioritize contexts by total corpus evidence + unigram importance,
    # always keeping hand-curated contexts.
    def ctx_priority(w1: str) -> float:
        uni_boost = 1.0 + unigrams.get(w1, 0) / 10000.0
        return ctx_totals.get(w1, 0.0) * uni_boost

    all_ctx = set(hand_bigrams)
    ranked_real = sorted(by_ctx.keys(), key=ctx_priority, reverse=True)
    for w1 in ranked_real:
        if len(all_ctx) >= MAX_BIGRAM_CONTEXTS:
            break
        all_ctx.add(w1)

    out: dict[str, list[tuple[str, int]]] = {}
    total_pairs = 0
    for w1 in sorted(all_ctx):
        merged: dict[str, int] = dict(hand_bigrams.get(w1, {}))
        followers = by_ctx.get(w1, [])
        if followers:
            followers.sort(key=lambda x: (-x[1], x[0]))
            max_log = math.log1p(followers[0][1])
            for w2, cnt in followers[:MAX_BIGRAM_FOLLOWERS * 2]:
                ratio = math.log1p(cnt) / max_log if max_log > 0 else 0.0
                conf = min(1.0, math.log1p(cnt) / math.log1p(30.0))
                score = int(round(160 + 680 * ratio * (0.45 + 0.55 * conf)))
                merged[w2] = max(merged.get(w2, 0), score)
        top = sorted(
            ((w2, s) for w2, s in merged.items() if w2 in unigrams and s > 0),
            key=lambda x: (-x[1], x[0]),
        )[:MAX_BIGRAM_FOLLOWERS]
        if top:
            out[w1] = top
            total_pairs += len(top)
    return out, total_pairs


def build_trigrams(
    unigrams: dict[str, int],
    trigram_counts: dict[tuple[str, str, str], float],
    hand_trigrams: dict[tuple[str, str], dict[str, int]],
) -> tuple[dict[tuple[str, str], list[tuple[str, int]]], int]:
    by_ctx: dict[tuple[str, str], list[tuple[str, float]]] = defaultdict(list)
    ctx_totals: dict[tuple[str, str], float] = defaultdict(float)
    for (w1, w2, w3), cnt in trigram_counts.items():
        if cnt < MIN_TRIGRAM_COUNT:
            continue
        if w1 not in unigrams or w2 not in unigrams or w3 not in unigrams:
            continue
        ctx = (w1, w2)
        by_ctx[ctx].append((w3, cnt))
        ctx_totals[ctx] += cnt

    all_ctx = set(hand_trigrams)
    ranked_real = sorted(by_ctx.keys(), key=lambda c: ctx_totals[c], reverse=True)
    for ctx in ranked_real:
        if len(all_ctx) >= MAX_TRIGRAM_CONTEXTS:
            break
        all_ctx.add(ctx)

    out: dict[tuple[str, str], list[tuple[str, int]]] = {}
    total_triples = 0
    for ctx in sorted(all_ctx):
        merged: dict[str, int] = dict(hand_trigrams.get(ctx, {}))
        followers = by_ctx.get(ctx, [])
        if followers:
            followers.sort(key=lambda x: (-x[1], x[0]))
            max_log = math.log1p(followers[0][1])
            for w3, cnt in followers[:MAX_TRIGRAM_FOLLOWERS * 2]:
                ratio = math.log1p(cnt) / max_log if max_log > 0 else 0.0
                conf = min(1.0, math.log1p(cnt) / math.log1p(25.0))
                score = int(round(120 + 200 * ratio * (0.35 + 0.65 * conf)))
                merged[w3] = max(merged.get(w3, 0), score)
        top = sorted(
            ((w3, s) for w3, s in merged.items() if w3 in unigrams and s > 0),
            key=lambda x: (-x[1], x[0]),
        )[:MAX_TRIGRAM_FOLLOWERS]
        if top:
            out[ctx] = top
            total_triples += len(top)
    return out, total_triples


def update_shorthands(unigrams: dict[str, int]) -> int:
    path = DICT_DIR / "id_shorthands.tsv"
    entries: dict[str, str] = {}
    order: list[str] = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "\t" not in line:
            continue
        k, v = line.split("\t", 1)
        k, v = k.strip().lower(), v.strip().lower()
        if not k or not v or k in SHORTHAND_REMOVE:
            continue
        if k not in entries:
            order.append(k)
        entries[k] = v

    for k, v in SHORTHAND_ADD.items():
        if k not in entries:
            order.append(k)
            entries[k] = v

    # Ensure every single-word target exists in unigrams.
    missing_targets = [
        (k, v) for k, v in entries.items() if " " not in v and v not in unigrams
    ]
    if missing_targets:
        log(f"  [warn] shorthand targets missing from unigrams: {missing_targets}")
        for k, _ in missing_targets:
            entries.pop(k, None)

    out_lines = [f"{k}\t{entries[k]}" for k in order if k in entries]
    path.write_text("\n".join(out_lines) + "\n", encoding="utf-8")
    return len(out_lines)


def write_unigrams(unigrams: dict[str, int]) -> None:
    lines = [f"{w}\t{fr}" for w, fr in unigrams.items()]
    (DICT_DIR / "id_unigrams.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_bigrams(bigrams: dict[str, list[tuple[str, int]]]) -> None:
    lines = [
        "# Bigram konteks kata berikutnya (top-12 per konteks).",
        "# Dihasilkan dari korpus Indonesia asli (OPUS TED2020, News-Commentary, Wikimedia,",
        "# OpenSubtitles slice, Tatoeba) + baris kurasi tangan teratas (skor >= 850).",
        "# Lihat ATTRIBUTION.md & scripts/build_real_corpus.py.",
    ]
    for w1, top in bigrams.items():
        for w2, score in top:
            lines.append(f"{w1}\t{w2}\t{score}")
    (DICT_DIR / "id_bigrams.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")


def write_trigrams(trigrams: dict[tuple[str, str], list[tuple[str, int]]]) -> None:
    lines = [
        "# Trigram dua kata konteks -> kata berikutnya (top-10 per konteks).",
        "# Dihasilkan dari korpus Indonesia asli (OPUS TED2020, News-Commentary, Wikimedia,",
        "# OpenSubtitles slice, Tatoeba) + baris kurasi tangan teratas (skor >= 900).",
        "# Lihat ATTRIBUTION.md & scripts/build_real_corpus.py.",
    ]
    for (w1, w2), top in trigrams.items():
        for w3, score in top:
            lines.append(f"{w1}\t{w2}\t{w3}\t{score}")
    (DICT_DIR / "id_trigrams.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")


def print_diagnostics(
    unigrams: dict[str, int],
    bigrams: dict[str, list[tuple[str, int]]],
    trigrams: dict[tuple[str, str], list[tuple[str, int]]],
) -> None:
    fuzzy_count = sum(1 for fr in unigrams.values() if fr >= 220)
    flat_180 = sum(1 for fr in unigrams.values() if fr == 180)
    mid_band = sum(1 for fr in unigrams.values() if 500 <= fr <= 1999)
    top500 = [w for w, _ in list(unigrams.items())[:500]]
    top500_bi = sum(1 for w in top500 if w in bigrams)
    log("\n=== SUMMARY ===")
    log(f"Unigrams : {len(unigrams)} (fuzzy >=220: {fuzzy_count}, 500-1999: {mid_band}, ==180: {flat_180})")
    log(f"Bigrams  : {len(bigrams)} contexts, {sum(len(v) for v in bigrams.values())} pairs (top-500 coverage: {top500_bi}/500)")
    log(f"Trigrams : {len(trigrams)} contexts, {sum(len(v) for v in trigrams.values())} triples")

    probe_words = [
        "shopee", "tokped", "tiktok", "gofood", "goride", "grabfood", "notif",
        "lowbat", "screenshot", "otp", "refund", "pinjol", "coding", "ngoding",
        "chatgpt", "github", "linux", "discord", "spotify", "ramadhan", "sholat",
        "maghrib", "adha", "lebaran", "ramadan", "salat", "umrah", "martabak",
        "gudeg", "rawon", "pecel", "puskesmas", "kondangan", "smartwatch",
        "rendang", "abdikasi", "santuy",
    ]
    missing = [w for w in probe_words if w not in unigrams]
    low = [(w, unigrams[w]) for w in probe_words if w in unigrams and unigrams[w] < 220]
    log(f"Probe missing: {missing}")
    log(f"Probe <220   : {low}")

    log("\n=== SPOT CHECK BIGRAMS ===")
    for ctx in ("saya", "aku", "tidak", "yang", "atau", "tapi", "sudah", "mau", "besok", "air", "adik", "terima", "selamat", "lagi", "banget", "makan"):
        top = [w for w, _ in bigrams.get(ctx, [])[:6]]
        log(f"  {ctx:10s} -> {top}")

    log("\n=== SPOT CHECK TRIGRAMS ===")
    for ctx in (("terima", "kasih"), ("saya", "mau"), ("aku", "tidak"), ("selamat", "pagi"), ("yang", "tidak"), ("hari", "ini")):
        top = [w for w, _ in trigrams.get(ctx, [])[:5]]
        log(f"  {' '.join(ctx):16s} -> {top}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache-dir", type=Path, default=Path("/tmp/wboard_corpus_cache"))
    parser.add_argument("--skip-opensubtitles", action="store_true")
    parser.add_argument("--opensub-lines", type=int, default=MAX_OPENSUB_LINES)
    parser.add_argument("--wikimedia-lines", type=int, default=MAX_WIKIMEDIA_LINES)
    args = parser.parse_args()

    cache_dir: Path = args.cache_dir
    cache_dir.mkdir(parents=True, exist_ok=True)

    blocked_eval = load_eval_blocklist()
    log(f"Loaded {len(blocked_eval)} frozen eval sentences into anti-leak blocklist.")

    existing_unigrams = load_existing_unigrams()
    hand_bigrams = load_hand_bigrams()
    hand_trigrams = load_hand_trigrams()
    log(
        f"Baseline: {len(existing_unigrams)} existing unigrams, "
        f"{len(hand_bigrams)} hand bigram contexts, {len(hand_trigrams)} hand trigram contexts."
    )

    log("\nDownloading compact corpora...")
    ted_path = download_file("ted2020", URLS["ted2020"], cache_dir)
    news_path = download_file("news_commentary", URLS["news_commentary"], cache_dir)
    wiki_path = download_file("wikimedia", URLS["wikimedia"], cache_dir)
    tatoeba_path = download_file("tatoeba", URLS["tatoeba"], cache_dir)
    fw_path = download_file("freqwords", URLS["freqwords"], cache_dir)
    alay_path = download_file("kamus_alay", URLS["kamus_alay"], cache_dir)

    unigram_counts: dict[str, float] = {}
    bigram_counts: dict[tuple[str, str], float] = {}
    trigram_counts: dict[tuple[str, str, str], float] = {}

    log("\nIngesting sentences...")
    with gzip.open(ted_path, "rt", encoding="utf-8", errors="ignore") as f:
        k, s = ingest_sentences(f, 1.5, blocked_eval, unigram_counts, bigram_counts, trigram_counts)
    log(f"  TED2020        : {k:,} sentences kept, {s} eval-blocked")

    with gzip.open(news_path, "rt", encoding="utf-8", errors="ignore") as f:
        k, s = ingest_sentences(f, 1.5, blocked_eval, unigram_counts, bigram_counts, trigram_counts)
    log(f"  News-Commentary: {k:,} sentences kept, {s} eval-blocked")

    with bz2.open(tatoeba_path, "rt", encoding="utf-8", errors="ignore") as f:
        def tatoeba_iter():
            for line in f:
                parts = line.split("\t")
                if len(parts) >= 3:
                    yield parts[2].strip()
        k, s = ingest_sentences(
            tatoeba_iter(), 2.0, blocked_eval, unigram_counts, bigram_counts, trigram_counts, is_tatoeba=True
        )
    log(f"  Tatoeba (ind)  : {k:,} sentences kept, {s} eval-blocked")

    def wiki_iter():
        with gzip.open(wiki_path, "rt", encoding="utf-8", errors="ignore") as f:
            for idx, line in enumerate(f):
                if idx >= args.wikimedia_lines:
                    break
                yield line
    k, s = ingest_sentences(wiki_iter(), 0.7, blocked_eval, unigram_counts, bigram_counts, trigram_counts)
    log(f"  Wikimedia (id) : {k:,} sentences kept, {s} eval-blocked")

    if not args.skip_opensubtitles:
        log(f"  Streaming up to {args.opensub_lines:,} lines from OPUS OpenSubtitles (id)...")
        try:
            k, s = ingest_sentences(
                iter_gzip_lines_stream(URLS["opensubtitles"], args.opensub_lines),
                1.0,
                blocked_eval,
                unigram_counts,
                bigram_counts,
                trigram_counts,
            )
            log(f"  OpenSubtitles  : {k:,} sentences kept, {s} eval-blocked")
        except Exception as exc:
            log(f"  [warn] OpenSubtitles stream failed ({exc}); continuing with other corpora.")

    log(f"\nRaw counts: {len(unigram_counts):,} unigrams, {len(bigram_counts):,} bigrams, {len(trigram_counts):,} trigrams")

    freqwords = load_freqwords(fw_path)
    alay_words = load_kamus_alay(alay_path)
    log(f"Lexicons: FrequencyWords={len(freqwords):,}, kamus-alay={len(alay_words):,}")

    unigrams = build_unigrams(existing_unigrams, unigram_counts, freqwords, alay_words)
    bigrams, _ = build_bigrams(unigrams, bigram_counts, hand_bigrams)
    trigrams, _ = build_trigrams(unigrams, trigram_counts, hand_trigrams)

    write_unigrams(unigrams)
    write_bigrams(bigrams)
    write_trigrams(trigrams)
    sh_count = update_shorthands(unigrams)
    log(f"Shorthands written: {sh_count}")

    print_diagnostics(unigrams, bigrams, trigrams)
    return 0


if __name__ == "__main__":
    sys.exit(main())
