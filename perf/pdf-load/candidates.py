#!/usr/bin/env python3
"""PDF에 사진을 넣는 방법의 후보를 같은 조건으로 잰다 (docs/performance.md "PDF의 사진: 방법 고르기").

앱을 거치지 않는다. 사진과 인쇄 화면을 닮은 HTML을 nginx로 내주고, Gotenberg가 그 주소를 열어 PDF로 만들게 한다.
후보마다 Gotenberg를 새로 띄워 작은 화면으로 예열한 뒤 한 번 그리고, 걸린 시간·PDF 크기·필요한 메모리를 적는다.

  python3 perf/pdf-load/candidates.py prepare <휴대폰 사진 폴더> <작업 폴더>   # 사진 300장(<작업 폴더>/originals)과 크기별 WebP·JPEG 만들기
  python3 perf/pdf-load/candidates.py measure <작업 폴더> [--limit 1g] [--only 이름,...]

prepare에는 Pillow와 cwebp가 필요하다(`pip install pillow`, `brew install webp`). measure는 표준 라이브러리와 docker만 쓴다.
휴대폰 사진은 perf/image-size/fetch_samples.py가 받는 10장을 쓴다.
"""
import argparse
import concurrent.futures
import json
import os
import pathlib
import random
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid

WIDTHS = [480, 1080, 1280, 1440, 1600, 1920]
PAGE = (1280, 720)  # 인쇄 화면의 한 쪽(css/print.css)
SCREEN = 1920  # PDF를 띄울 화면의 폭. 사진 크기를 고르는 기준
GOTENBERG_IMAGE = "gotenberg/gotenberg:9.11-chromium"  # compose.yaml과 같은 태그
PREFIX = os.environ.get("CANDIDATES_PREFIX", "pdf-candidates")
PORT = int(os.environ.get("CANDIDATES_PORT", "3300"))

# 덱의 모양. 사진은 모두 서로 다른 파일이다.
#   h300: 100장, 사진 300장(덱당 상한). 사진 꽉 60장 + 구성원 40장(한 장에 6명)
#   h100: 100장, 사진 100장. 모든 장이 사진 꽉
SHAPES = {"h300": (60, 40), "h100": (100, 0)}

# 후보. big은 사진 꽉 칸, small은 구성원 칸에 넣는 파일이고 how는 화면이 사진을 다루는 방법이다.
#   as-is: <img>에 그대로 넣고 모두 풀릴 때까지 기다린다(고치기 전의 인쇄 화면)
#   loaded: <img>에 그대로 넣고 받을 때까지만 기다린다(JPEG 파일을 미리 만들어 둔 경우에 쓸 방법. 미리 풀어 두지 않는다)
#   to-jpeg: 화면이 받아서 JPEG으로 바꿔 넣는다
CANDIDATES = {
    "webp-1080": dict(big="1080.webp", small="1080.webp", how="as-is"),
    "webp-1280": dict(big="1280.webp", small="1280.webp", how="as-is"),
    "webp-1440": dict(big="1440.webp", small="1440.webp", how="as-is"),
    "webp-1600": dict(big="1600.webp", small="1600.webp", how="as-is"),
    "webp-1920": dict(big="1920.webp", small="1920.webp", how="as-is"),
    "webp-1920-chunks": dict(big="1920.webp", small="1920.webp", how="as-is", chunks=4),
    "webp-fit": dict(big="1920.webp", small="480.webp", how="as-is"),
    "jpeg-file-fit": dict(big="1920.jpg", small="480.jpg", how="loaded"),
    "to-jpeg-1920": dict(big="1920.webp", small="1920.webp", how="to-jpeg"),
    "to-jpeg-fit": dict(big="1920.webp", small="480.webp", how="to-jpeg"),
}

TO_JPEG = """
const canvas = document.createElement('canvas');
const context = canvas.getContext('2d', { willReadFrequently: true });
const loaded = [];
for (const img of document.querySelectorAll('img')) {
  const bitmap = await createImageBitmap(await (await fetch(img.dataset.src)).blob());
  canvas.width = bitmap.width; canvas.height = bitmap.height;
  context.drawImage(bitmap, 0, 0);
  bitmap.close();
  const jpeg = await new Promise((done) => canvas.toBlob(done, 'image/jpeg', 0.85));
  loaded.push(new Promise((ok, no) => { img.onload = ok; img.onerror = no; }));
  img.src = URL.createObjectURL(jpeg);
}
canvas.width = canvas.height = 0;
await Promise.all(loaded);
"""
AS_IS = "await Promise.all([...document.querySelectorAll('img')].map((img) => img.decode()));"
LOADED = """
await Promise.all([...document.querySelectorAll('img')].map((img) => new Promise((ok, no) => {
  if (img.complete) { img.naturalWidth > 0 ? ok() : no(new Error('img')); } else { img.onload = ok; img.onerror = no; }
})));
"""
SCRIPTS = {"as-is": AS_IS, "loaded": LOADED, "to-jpeg": TO_JPEG}


def sh(*args, check=True):
    return subprocess.run(args, capture_output=True, text=True, check=check).stdout.strip()


# ── prepare ──

def prepare(samples, work):
    from PIL import Image, ImageOps  # 여기서만 쓴다

    sources = [ImageOps.exif_transpose(Image.open(path)).convert("RGB") for path in sorted(samples.glob("*.jpg"))]
    assert sources, f"{samples}에 .jpg가 없다"
    out = work / "site" / "img"
    out.mkdir(parents=True, exist_ok=True)
    originals = work / "originals"  # heavy.py가 앱에 올릴 파일
    originals.mkdir(exist_ok=True)
    rng = random.Random(54)
    crops = []
    for number in range(300):  # 원본의 70~95%를 16:9로, 자리를 바꿔 가며 잘라 서로 다른 사진을 만든다
        source = sources[number % len(sources)]
        scale = rng.uniform(0.70, 0.95)
        width = int(source.width * scale)
        height = int(width * 9 / 16)
        if height > source.height * scale:
            height = int(source.height * scale)
            width = int(height * 16 / 9)
        left, top = rng.randint(0, source.width - width), rng.randint(0, source.height - height)
        crops.append((number + 1, source.crop((left, top, left + width, top + height))))

    def variants(item):
        number, crop = item
        # 화면이 올리기 전에 줄이는 것과 같은 크기(긴 변 2048, 품질 0.92)
        upload = crop if crop.width <= 2048 else crop.resize((2048, round(2048 * crop.height / crop.width)), Image.LANCZOS)
        upload.save(originals / f"{number:03d}.jpg", quality=92)
        for width in WIDTHS:
            small = crop.resize((width, round(width * crop.height / crop.width)), Image.LANCZOS)
            png = out / f"{number:03d}-{width}.png"
            small.save(png)
            # 서버와 같은 설정: 손실 WebP 품질 80(app.image.webp-quality)
            subprocess.run(["cwebp", "-quiet", "-q", "80", str(png), "-o", str(png.with_suffix(".webp"))], check=True)
            small.save(png.with_suffix(".jpg"), quality=85)
            png.unlink()

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        list(pool.map(variants, crops))
    for width in WIDTHS:
        for extension in ("webp", "jpg"):
            total = sum(path.stat().st_size for path in out.glob(f"*-{width}.{extension}"))
            print(f"{width}.{extension}: 평균 {total / 300 / 1024:.0f}KB")


# ── 인쇄 화면을 닮은 HTML ──

def page_html(shape, candidate, slides=None):
    full, member = SHAPES[shape]
    origin = "http://img/img/"  # 화면(http://web/)과 다른 출처다. 운영에서도 사진은 다른 주소(R2)에서 온다
    source = "data-src" if candidate["how"] == "to-jpeg" else "src"
    photo = 0
    sections = []
    for slide in range(full + member):
        if slide < full:
            photo += 1
            body = f'<div class="slot full"><img {source}="{origin}{photo:03d}-{candidate["big"]}"></div>'
        else:  # 구성원 6명. 칸은 정사각형이고 사진(16:9)은 칸을 채우도록 옆으로 넘친다(넘친 곳은 칸이 자른다)
            body = ""
            for seat in range(6):
                photo += 1
                body += (f'<div class="slot seat" style="left:{6 + seat * 15}%">'
                         f'<img {source}="{origin}{photo:03d}-{candidate["small"]}"></div>')
        sections.append(f'<section class="page">{body}<p>슬라이드 {slide + 1}</p></section>')
    if slides is not None:
        sections = sections[slides[0]:slides[1]]
    script = SCRIPTS[candidate["how"]]
    return f"""<!doctype html><meta charset="utf-8"><title>{shape}</title>
<style>
@page {{ size: {PAGE[0]}px {PAGE[1]}px; margin: 0; }}
html, body {{ margin: 0; }}
.page {{ position: relative; width: {PAGE[0]}px; height: {PAGE[1]}px; overflow: hidden; break-after: page; }}
.slot {{ position: absolute; overflow: hidden; }}
.full {{ inset: 0; }}
.full img {{ position: absolute; inset: 0; width: 100%; height: 100%; }}
.seat {{ top: 30%; width: 9%; aspect-ratio: 1; }}
.seat img {{ position: absolute; top: 0; left: -38.89%; width: 177.78%; height: 100%; }}
p {{ position: absolute; left: 40px; bottom: 20px; margin: 0; font: 32px sans-serif; color: #fff; }}
</style>
{"".join(sections)}
<script type="module">
try {{ {script} window.printStatus = 'ready'; }} catch (error) {{ window.printStatus = 'failed'; throw error; }}
</script>"""


# ── measure ──

class Gotenberg:

    def __init__(self, work, limit):
        self.name, self.web, self.network = f"{PREFIX}-gotenberg", f"{PREFIX}-web", PREFIX
        self.work, self.limit = work, limit

    def start(self):
        sh("docker", "rm", "-f", self.name, check=False)
        if not sh("docker", "network", "ls", "-q", "-f", f"name=^{self.network}$"):
            sh("docker", "network", "create", self.network)
        if not sh("docker", "ps", "-q", "-f", f"name=^{self.web}$"):
            sh("docker", "run", "-d", "--name", self.web, "--network", self.network, "--network-alias", "web",
               "--network-alias", "img", "-v", f"{self.work.resolve()}/site:/usr/share/nginx/html:ro", "nginx:1.30-alpine")
        # compose.yaml의 gotenberg와 같은 설정. CPU는 운영 서버(2 vCPU)에 맞춘다.
        sh("docker", "run", "-d", "--name", self.name, "--network", self.network, "--cpus", "2",
           "--memory", self.limit, "--memory-swap", self.limit, "-p", f"127.0.0.1:{PORT}:3000",
           "-e", "API_TIMEOUT=65s", "-e", "CHROMIUM_MAX_CONCURRENCY=1", "-e", "CHROMIUM_DISABLE_WEB_SECURITY=true",
           GOTENBERG_IMAGE)
        for _ in range(100):
            try:
                urllib.request.urlopen(f"http://127.0.0.1:{PORT}/health", timeout=2).read()
                return
            except OSError:
                time.sleep(0.3)
        raise SystemExit("Gotenberg가 뜨지 않았다")

    def stop(self, everything=False):
        sh("docker", "rm", "-f", self.name, check=False)
        if everything:
            sh("docker", "rm", "-f", self.web, check=False)
            sh("docker", "network", "rm", self.network, check=False)

    def post(self, path, fields, files=()):
        boundary = uuid.uuid4().hex
        body = b"".join(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode()
                        for key, value in fields.items())
        for filename, data in files:
            body += (f'--{boundary}\r\nContent-Disposition: form-data; name="files"; filename="{filename}"\r\n'
                     "Content-Type: application/pdf\r\n\r\n").encode() + data + b"\r\n"
        body += f"--{boundary}--\r\n".encode()
        request = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", data=body,
                                         headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
        try:
            with urllib.request.urlopen(request, timeout=70) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.read()
        except OSError as error:
            return 0, str(error).encode()

    def render(self, page):
        # 앱의 GotenbergClient가 보내는 것과 같은 폼
        return self.post("/forms/chromium/convert/url", {
            "url": f"http://web/{page}", "preferCssPageSize": "true", "paperWidth": f"{PAGE[0]}px",
            "paperHeight": f"{PAGE[1]}px", "marginTop": "0", "marginBottom": "0", "marginLeft": "0", "marginRight": "0",
            "printBackground": "true", "waitForExpression": "window.printStatus !== undefined",
            "failOnResourceHttpStatusCodes": "[499,599]", "failOnResourceLoadingFailed": "true",
            "failOnConsoleExceptions": "true"})

    def cgroup(self, name):
        return sh("docker", "exec", self.name, "cat", "/sys/fs/cgroup/" + name, check=False)


class Sampler:
    """컨테이너 안에서 0.2초마다 메모리를 읽는다. 필요한 메모리 = memory.current - 비울 수 있는 파일 캐시."""

    LOOP = ('while true; do echo "$(cat /sys/fs/cgroup/memory.current) '
            '$(grep -E "^(active_file|inactive_file) " /sys/fs/cgroup/memory.stat | cut -d" " -f2 | tr "\\n" " ")"; sleep 0.2; done')

    def __init__(self, container):
        self.need = 0
        self.process = subprocess.Popen(["docker", "exec", container, "sh", "-c", self.LOOP], stdout=subprocess.PIPE, text=True)
        self.thread = threading.Thread(target=self.read, daemon=True)
        self.thread.start()

    def read(self):
        for line in self.process.stdout:
            numbers = line.split()
            if len(numbers) == 3:
                current, active, inactive = map(int, numbers)
                self.need = max(self.need, current - active - inactive)

    def stop(self):
        self.process.kill()
        self.thread.join(timeout=2)
        return self.need / 2 ** 20


def measure(work, limit, only, shapes):
    site = work / "site"
    (site / "warm.html").write_text(page_html("h100", CANDIDATES["webp-1080"], slides=(0, 1)))
    gotenberg = Gotenberg(work, limit)
    rows = []
    for shape in shapes:
        for name, candidate in CANDIDATES.items():
            if only and name not in only:
                continue
            chunks = candidate.get("chunks", 1)
            total = sum(SHAPES[shape])
            pages = []
            for chunk in range(chunks):
                page = f"{shape}-{name}-{chunk}.html"
                span = (total * chunk // chunks, total * (chunk + 1) // chunks)
                (site / page).write_text(page_html(shape, candidate, slides=span))
                pages.append(page)
            gotenberg.start()
            gotenberg.render("warm.html")
            time.sleep(1)
            sampler = Sampler(gotenberg.name)
            begin = time.monotonic()
            answers = [gotenberg.render(page) for page in pages]
            if chunks > 1 and all(status == 200 for status, _ in answers):
                # 묶음을 합친다. 파일 이름 순서대로 붙는다.
                answers = [gotenberg.post("/forms/pdf/merge", {},
                                          [(f"{index:02d}.pdf", data) for index, (_, data) in enumerate(answers)])]
            elapsed = time.monotonic() - begin
            time.sleep(0.5)
            need = sampler.stop()
            status, data = answers[-1]
            ok = all(code == 200 for code, _ in answers) and data[:5] == b"%PDF-"
            events = dict(line.split() for line in gotenberg.cgroup("memory.events").splitlines())
            if ok:
                (work / "out").mkdir(exist_ok=True)
                (work / "out" / f"{shape}-{name}.pdf").write_bytes(data)
            row = {"shape": shape, "candidate": name, "limit": limit, "ok": ok, "status": status,
                   "seconds": round(elapsed, 1), "pdf_mb": round(len(data) / 1e6, 1) if ok else None,
                   "need_mib": round(need), "oom_kill": int(events.get("oom_kill", 0)),
                   "error": None if ok else data[:160].decode(errors="replace")}
            rows.append(row)
            print(json.dumps(row, ensure_ascii=False), flush=True)
    gotenberg.stop(everything=True)
    print("\n| 덱 | 후보 | 상한 | 결과 | 시간 | PDF | 필요한 메모리 |\n|---|---|---|---|---|---|---|")
    for row in rows:
        result = "성공" if row["ok"] else f"실패({row['status']}, OOM {row['oom_kill']})"
        size = f"{row['pdf_mb']}MB" if row["ok"] else "-"
        print(f"| {row['shape']} | {row['candidate']} | {row['limit']} | {result} | {row['seconds']}초 | {size} | {row['need_mib']}MiB |")


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    prepare_parser = commands.add_parser("prepare")
    prepare_parser.add_argument("samples", type=pathlib.Path)
    prepare_parser.add_argument("work", type=pathlib.Path)
    measure_parser = commands.add_parser("measure")
    measure_parser.add_argument("work", type=pathlib.Path)
    measure_parser.add_argument("--limit", default="1g")
    measure_parser.add_argument("--only", default="")
    measure_parser.add_argument("--shapes", default="h300,h100")
    args = parser.parse_args()
    if args.command == "prepare":
        prepare(args.samples, args.work)
    else:
        measure(args.work, args.limit, set(filter(None, args.only.split(","))), args.shapes.split(","))


if __name__ == "__main__":
    main()
