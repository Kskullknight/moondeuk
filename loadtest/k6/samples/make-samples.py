#!/usr/bin/env python3
"""부하테스트 생성 샘플 PDF 세트 — 운영 분포에 맞춰 만든다 (DEV-524).

사용: python3 loadtest/k6/samples/make-samples.py [--src <텍스트 PDF 들이 있는 폴더>] [--out loadtest/k6/samples]
필요: pypdf, Pillow (pip). 렌더러(poppler 등)는 쓰지 않는다 — 텍스트 페이지는 --src 의 실제 PDF 에서 페이지를 떼어 오고,
무거운(사진·스캔) 페이지는 Pillow 로 합성한 JPEG 페이지다. 같은 입력이면 같은 바이트가 나온다(seed 고정).

근거(prod Langfuse 2026-10-06~07 파일 단위 100개, prod 로그 14일):
  페이지 구간  1-5쪽 30% | 6-9쪽 18% | 10-17쪽 24% | 18-29쪽 14% | 30-49쪽 6% | 50-89쪽 8%   → 9쪽 이하(통째 생성) 48%
  파일 MB      p25 1.1 · p50 3.0 · p75 5.9 · p90 11.5 · 최대 27   페이지당 MB  p25 0.10 · p50 0.19 · p75 0.33 · p90 0.68
  전사 창(5쪽)이 4.5MB 를 넘으면 다운샘플(운영 창의 약 14%) → 페이지당 0.95MB 짜리 하나를 넣어 그 경로도 탄다

출력: <out>/*.pdf (gitignore), <out>/manifest.json, 그리고 k6 `-e SAMPLES=...` 에 그대로 쓸 가중치 문자열.
"""
import argparse
import io
import json
import random
import sys
from pathlib import Path

try:
    from PIL import Image, ImageDraw
    from pypdf import PdfReader, PdfWriter
except ImportError as e:
    sys.exit(f"pypdf 와 Pillow 가 필요합니다: pip3 install pypdf Pillow ({e})")

# (파일명, 페이지 수, 구성, 가중치, 설명). 구성: "text" 실제 텍스트 페이지 / ("image", 페이지당 MB) 합성 사진 페이지 /
# ("mixed", 페이지당 MB) 텍스트·사진 번갈아. 가중치 합 100 = 생성 100건 중 몇 건.
SAMPLES = [
    ("s01_photo3.pdf", 3, ("image", 0.35), 12, "사진 3장 업로드(images.pdf) — 통째"),
    ("s02_slides5.pdf", 5, "text", 13, "짧은 슬라이드 — 통째"),
    ("s12_scan5.pdf", 5, ("image", 1.0), 5, "5쪽 스캔 5MB — 전사 창 1개가 4.5MB 초과 → 다운샘플 경로"),
    ("s03_notes8.pdf", 8, "text", 10, "노트 8쪽 — 통째(창 2)"),
    ("s04_scan9.pdf", 9, ("image", 0.19), 8, "스캔 9쪽 1.7MB — 통째 상한"),
    ("s05_lecture13.pdf", 13, ("mixed", 0.19), 14, "강의 13쪽 2.5MB — 클러스터 최소(창 3, k 2). 운영 p50"),
    ("s06_slides17.pdf", 17, "text", 10, "슬라이드 17쪽 — 창 4·k 3"),
    ("s07_deck21.pdf", 21, ("image", 0.28), 8, "사진 덱 21쪽 5.9MB — 운영 p75"),
    ("s08_book29.pdf", 29, "text", 6, "교재 29쪽 — 창 7·k 6"),
    ("s09_heavy45.pdf", 45, ("image", 0.26), 6, "45쪽 11.5MB — 운영 p90, 창 11"),
    ("s11_long61.pdf", 61, ("mixed", 0.19), 5, "61쪽 11.6MB — 창 15"),
    ("s10_long85.pdf", 85, ("image", 0.32), 3, "85쪽 27MB — 운영 최대, 창 21"),
]

A4 = (1240, 1754)  # 150dpi


def image_page(target_bytes, rnd, title):
    """사진·스캔 느낌의 JPEG 한 장을 target_bytes ±10% 로. 노이즈 양으로 압축 크기를 맞춘다."""
    base = Image.new("RGB", A4, (245, 243, 238))
    d = ImageDraw.Draw(base)
    d.rectangle([80, 90, A4[0] - 80, 190], fill=(40, 60, 110))
    d.text((100, 120), title, fill=(255, 255, 255))
    for i in range(18):  # 글줄 흉내
        y = 260 + i * 70
        d.rectangle([110, y, 110 + rnd.randint(500, 1000), y + 22], fill=(70, 70, 70))
    best = None
    for quality in (85, 92, 97):  # 노이즈 상한에서도 모자라면 JPEG 품질을 올린다(큰 페이지: 0.9MB 이상)
        lo, hi = 0.0, 1.0
        for _ in range(14):  # 노이즈 세기 이분 탐색 — 노이즈가 많을수록 JPEG 가 커진다
            amp = (lo + hi) / 2
            noise = Image.effect_noise(A4, 64 * amp + 1).convert("RGB")
            img = Image.blend(base, noise, amp * 0.6)
            # Pillow 는 PDF 로 저장할 때 JPEG 를 다시 인코딩한다 — 크기는 PDF 로 저장한 결과로 재야 맞는다
            buf = io.BytesIO()
            img.save(buf, "PDF", resolution=150, quality=quality)
            size = buf.tell()
            if best is None or abs(size - target_bytes) < abs(len(best) - target_bytes):
                best = buf.getvalue()
            if abs(size - target_bytes) <= target_bytes * 0.08:
                break
            if size < target_bytes:
                lo = amp
            else:
                hi = amp
        if abs(len(best) - target_bytes) <= target_bytes * 0.08:
            break
    return PdfReader(io.BytesIO(best)).pages[0]


def text_pages(src_readers, count, rnd):
    """--src 의 실제 PDF 들에서 count 쪽을 이어 붙인다(파일 하나를 넘으면 다음 파일로)."""
    pages = []
    start = rnd.randrange(len(src_readers))
    i = start
    while len(pages) < count:
        r = src_readers[i % len(src_readers)]
        for p in r.pages:
            pages.append(p)
            if len(pages) == count:
                break
        i += 1
    return pages


def build(name, count, kind, out_dir, src_readers, rnd):
    writer = PdfWriter()
    if kind == "text":
        for p in text_pages(src_readers, count, rnd):
            writer.add_page(p)
    else:
        mode, per_page_mb = kind
        texts = text_pages(src_readers, count, rnd) if mode == "mixed" else []
        for n in range(count):
            if mode == "mixed" and n % 2 == 0:
                writer.add_page(texts[n])
            else:
                writer.add_page(image_page(int(per_page_mb * 1e6), rnd, f"{name} p{n + 1}"))
    path = out_dir / name
    with open(path, "wb") as f:
        writer.write(f)
    return path.stat().st_size, len(PdfReader(path).pages)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", default="/Users/jh/Moondeuk/테스트용 문서", help="텍스트 페이지를 떼어 올 PDF 폴더")
    ap.add_argument("--out", default=str(Path(__file__).resolve().parent))
    a = ap.parse_args()
    src = sorted(Path(a.src).glob("*.pdf"))
    if not src:
        sys.exit(f"--src 에 PDF 가 없습니다: {a.src}")
    readers = [PdfReader(p) for p in src]
    out_dir = Path(a.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    rnd = random.Random(20261007)
    manifest = []
    total = 0
    for name, count, kind, weight, note in SAMPLES:
        size, pages = build(name, count, kind, out_dir, readers, rnd)
        total += size
        windows = 1 if pages <= 5 else -(-(pages - 1) // 4)
        manifest.append({"file": name, "pages": pages, "bytes": size, "weight": weight, "windows": windows,
                         "path": "fallback" if windows < 3 else f"cluster(k≈{min(windows - 1, 17)})", "note": note})
        print(f"{name:20s} {pages:3d}쪽 {size / 1e6:5.1f}MB  창 {windows:2d}  w{weight:2d}  {note}")
    env = ",".join(f"samples/{m['file']}:{m['weight']}" for m in manifest)
    (out_dir / "manifest.json").write_text(json.dumps({"samples": manifest, "SAMPLES": env}, ensure_ascii=False, indent=2) + "\n",
                                           encoding="utf-8")
    fallback = sum(m["weight"] for m in manifest if m["path"] == "fallback")
    print(f"\n합계 {total / 1e6:.0f}MB, 가중치 기준 통째 생성 {fallback}% / 클러스터 {100 - fallback}%")
    print(f"\n-e SAMPLES={env}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
