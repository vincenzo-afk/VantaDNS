"""Copy hev-socks5-tunnel into build-native/src with git symlinks resolved.

Windows checkouts without Developer Mode store symlinks as small text files holding the link
target; the NDK then compiles those paths as C. This replaces every symlink (git mode 120000,
across nested submodules) with a copy of what it points to.
"""
import os
import shutil
import subprocess
import sys

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
src = os.path.join(root, "native", "hev-socks5-tunnel")
dst = os.path.join(root, "build-native", "src", "hev-socks5-tunnel")

if not os.path.isfile(os.path.join(src, "Android.mk")):
    sys.exit("hev-socks5-tunnel missing: run 'git submodule update --init --recursive'")

shutil.rmtree(dst, ignore_errors=True)
shutil.copytree(src, dst, ignore=shutil.ignore_patterns(".git"))


def symlinks(repo):
    """Yield repo-relative paths of symlinks in repo and all nested submodules."""
    out = subprocess.run(["git", "-C", repo, "ls-files", "-s", "--recurse-submodules"],
                         capture_output=True, text=True, check=True).stdout
    for line in out.splitlines():
        meta, path = line.split("\t", 1)
        if meta.startswith("120000"):
            yield path


links = [rel for rel in symlinks(src) if not os.path.islink(os.path.join(src, rel))]
# Resolve repeatedly: a link may point at another link.
for _ in range(5):
    pending = []
    for rel in links:
        link = os.path.join(dst, rel)
        with open(link, encoding="utf-8") as f:
            target = f.read().strip()
        real = os.path.normpath(os.path.join(os.path.dirname(link), target))
        if os.path.isfile(real) and os.path.getsize(real) and not os.path.samefile(real, link):
            with open(real, "rb") as f:
                data = f.read()
            if os.path.relpath(real, dst).replace("\\", "/") in links and len(data) < 256:
                pending.append(rel)  # target is itself an unresolved link
                continue
            os.remove(link)
            with open(link, "wb") as f:
                f.write(data)
        elif os.path.isdir(real):
            os.remove(link)
            shutil.copytree(real, link)
        else:
            pending.append(rel)
    links = pending
    if not links:
        break
if links:
    sys.exit("unresolved symlinks: " + ", ".join(links))
print("native sources ready:", dst)
