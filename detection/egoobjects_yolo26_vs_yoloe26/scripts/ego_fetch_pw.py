"""EgoObjects 이미지 zip(39.8GB)에서 핸드폰·지갑 박스가 있는 이미지만 HTTP Range로 받는다 (전체를 받지 않음).

usage: python -I ego_fetch_pw.py <annotation json> <url.txt> <out_dir> --subset val|test [--list-only] [--max-gb 2]
"""
import io, json, os, sys, time, urllib.request, zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import PurePosixPath

CATS = {611: "wallet", 353: "mobile phone"}


class RangeFile(io.RawIOBase):
    def __init__(self, url):
        self.url, self.pos = url, 0
        req = urllib.request.Request(url, method="HEAD")
        with urllib.request.urlopen(req, timeout=60) as r:
            self.size = int(r.headers["Content-Length"])
        self.fetched = 0

    def seekable(self): return True
    def readable(self): return True
    def tell(self): return self.pos

    def seek(self, off, whence=0):
        self.pos = off if whence == 0 else (self.pos + off if whence == 1 else self.size + off)
        return self.pos

    def read(self, n=-1):
        if n is None or n < 0:
            n = self.size - self.pos
        if n == 0 or self.pos >= self.size:
            return b""
        end = min(self.pos + n, self.size) - 1
        for attempt in range(5):
            try:
                req = urllib.request.Request(self.url, headers={"Range": f"bytes={self.pos}-{end}"})
                with urllib.request.urlopen(req, timeout=120) as r:
                    data = r.read()
                break
            except Exception:
                if attempt == 4:
                    raise
                time.sleep(2 * (attempt + 1))
        self.pos += len(data)
        self.fetched += len(data)
        return data

    def readinto(self, b):
        data = self.read(len(b))
        b[: len(data)] = data
        return len(data)


def main():
    ev, url_file, out = sys.argv[1], sys.argv[2], sys.argv[3]
    list_only = "--list-only" in sys.argv
    max_gb = float(sys.argv[sys.argv.index("--max-gb") + 1]) if "--max-gb" in sys.argv else 2.0
    url = open(url_file, encoding="utf-8").read().strip()

    d = json.load(open(ev, encoding="utf-8"))
    subset = sys.argv[sys.argv.index("--subset") + 1] if "--subset" in sys.argv else "val"
    imgs = {im["id"]: im for im in d["images"] if im["subset"] == subset}
    need = set()
    for a in d["annotations"]:
        if a.get("category_id") in CATS and a["image_id"] in imgs:
            need.add(a["image_id"])
    names = {imgs[i]["url"] for i in need}
    print(f"{subset} images needed: {len(names)}", flush=True)

    rf = RangeFile(url)
    zf = zipfile.ZipFile(io.BufferedReader(rf, buffer_size=1 << 20))
    infos = {PurePosixPath(i.filename).name: i for i in zf.infolist() if not i.is_dir()}
    print(f"zip entries: {len(infos)}; central directory fetched: {rf.fetched/1e6:.1f} MB", flush=True)
    missing = sorted(n for n in names if n not in infos)
    sel = [infos[n] for n in names if n in infos]
    total = sum(i.compress_size for i in sel)
    print(f"found {len(sel)} / missing {len(missing)}; total compressed {total/1e9:.2f} GB", flush=True)
    if missing:
        print("missing examples:", missing[:5])
    print("example entry:", next(iter(infos.values())).filename)
    if list_only:
        return
    if total > max_gb * 1e9:
        print(f"STOP: {total/1e9:.2f} GB exceeds cap {max_gb} GB")
        return

    os.makedirs(os.path.join(out, "images"), exist_ok=True)

    def get(info):
        dst = os.path.join(out, "images", PurePosixPath(info.filename).name)
        if os.path.exists(dst) and os.path.getsize(dst) == info.file_size:
            return 0
        f = RangeFile.__new__(RangeFile)
        f.url, f.pos, f.size, f.fetched = url, 0, rf.size, 0
        z = zipfile.ZipFile.__new__(zipfile.ZipFile)
        # reuse parsed directory, separate file handle per thread
        z.__dict__.update(zf.__dict__)
        z.fp = io.BufferedReader(f, buffer_size=1 << 16)
        z._fileRefCnt = 2
        z._lock = __import__("threading").RLock()
        with z.open(info) as src:
            data = src.read()
        with open(dst, "wb") as w:
            w.write(data)
        return len(data)

    done, t0, nbytes = 0, time.time(), 0
    with ThreadPoolExecutor(8) as ex:
        for b in ex.map(get, sel):
            done += 1
            nbytes += b
            if done % 100 == 0 or done == len(sel):
                print(f"{done}/{len(sel)} images, {nbytes/1e6:.0f} MB, {time.time()-t0:.0f}s", flush=True)

    keep = {imgs[i]["url"] for i in need}
    sub = {"images": [im for im in d["images"] if im["subset"] == subset and im["url"] in keep],
           "annotations": [a for a in d["annotations"] if a["image_id"] in need],
           "categories": [{"id": k, "name": v} for k, v in CATS.items()]}
    json.dump(sub, open(os.path.join(out, f"annotations_{subset}_subset.json"), "w", encoding="utf-8"))
    print("saved annotations subset:", len(sub["images"]), "images,", len(sub["annotations"]), "annotations")


if __name__ == "__main__":
    main()
