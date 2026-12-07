"""Builds a release on GitHub, signs it here and makes a draft release.

    python tools/release/release.py 2.1.1

GitHub builds the APKs, this script signs them with the key from
local.properties and sends them back, and GitHub makes the draft. Everything
goes through git push, no GitHub token is needed. See docs/releasing.md.
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
REPO = "fucksynth/tg-ws-proxy-android"
PACKAGE = "io.github.fucksynth.tgwsproxy"
ABIS = ("arm64", "universal", "armv7")
AUTHOR = ["-c", "user.name=fucksynth", "-c", "user.email=fucksynth@users.noreply.github.com"]
# Login only through the saved one: no hidden windows that wait forever.
ENV = {**os.environ, "GIT_TERMINAL_PROMPT": "0", "GCM_INTERACTIVE": "never"}


def die(text):
    sys.exit("ERROR: " + text)


def git(*args, cwd=ROOT, binary=False, check=True):
    r = subprocess.run(["git", "-c", "credential.username=fucksynth", *args], cwd=cwd, env=ENV, capture_output=True)
    if check and r.returncode:
        die("git %s\n%s" % (" ".join(args), r.stderr.decode(errors="replace")))
    return r.stdout if binary else r.stdout.decode().strip()


def properties():
    out = {}
    for line in (ROOT / "local.properties").read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def remote_branch(remote, name):
    return git("ls-remote", remote, "refs/heads/" + name).split("\t")[0]


def run_state(workflow, sha):
    """Status of the newest run of the workflow for the commit (public API)."""
    url = "https://api.github.com/repos/%s/actions/workflows/%s/runs?head_sha=%s" % (REPO, workflow, sha)
    try:
        with urllib.request.urlopen(url, timeout=20) as r:
            runs = json.load(r)["workflow_runs"]
    except Exception:
        return None, ""
    runs = [r for r in runs if r["event"] == "push" and not r["head_branch"] == "main"]
    return (runs[0]["conclusion"] or runs[0]["status"], runs[0]["html_url"]) if runs else (None, "")


def wait(what, workflow, sha, done, minutes):
    print(what, flush=True)
    end, last = time.time() + minutes * 60, 0
    while time.time() < end:
        if done():
            return
        # 60 requests an hour without a token: ask once in two minutes.
        if time.time() - last > 120:
            last = time.time()
            state, url = run_state(workflow, sha)
            if state in ("failure", "cancelled", "timed_out", "startup_failure"):
                die("%s: %s" % (state, url))
        time.sleep(15)
    die("no result in %d minutes, see https://github.com/%s/actions" % (minutes, REPO))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("version")
    ap.add_argument("--remote", default="fucksynth")
    a = ap.parse_args()
    v, remote = a.version, a.remote
    if not re.fullmatch(r"\d+(\.\d+){1,3}", v):
        die("a version looks like 2.1.1")

    props = properties()
    tools = sorted((Path(props["sdk.dir"].replace("\\:", ":").replace("\\\\", "/")) / "build-tools").iterdir(),
                   key=lambda p: [int(x) for x in re.findall(r"\d+", p.name)])[-1]
    java = str(Path(os.environ["JAVA_HOME"]) / "bin" / "java") if os.environ.get("JAVA_HOME") else "java"
    signer = [java, "-jar", str(tools / "lib" / "apksigner.jar")]
    cert = re.search(r"CERT: ([0-9a-f]{64})", (ROOT / ".github/workflows/draft.yml").read_text(encoding="utf-8")).group(1)

    # 1. What we release is what is in main on GitHub.
    git("fetch", "-q", remote)
    commit = git("rev-parse", "HEAD")
    if git("status", "--porcelain"):
        die("there are uncommitted changes")
    if git("rev-parse", remote + "/main") != commit:
        die("HEAD is not %s/main: push main first" % remote)
    if 'versionName = "%s"' % v not in git("show", "HEAD:app/build.gradle.kts"):
        die("versionName in app/build.gradle.kts is not " + v)
    if git("ls-tree", "HEAD", "docs/releases/%s.md" % v) == "":
        die("no docs/releases/%s.md with the notes" % v)
    if git("ls-remote", remote, "refs/tags/" + v):
        die("%s is published already" % v)

    # 2. GitHub builds.
    unsigned = "unsigned/" + v
    for b in (unsigned, "signed/" + v, "release/" + v):
        if remote_branch(remote, b):
            git("push", "-q", remote, "--delete", b)
    git("push", "-q", remote, "%s:refs/heads/release/%s" % (commit, v))
    wait("GitHub is building %s (%s)..." % (v, commit[:7]), "android.yml", commit,
         lambda: remote_branch(remote, unsigned), 60)

    # 3. Check what came and sign it.
    git("fetch", "-q", remote, "refs/heads/" + unsigned)
    built = git("rev-parse", "FETCH_HEAD")
    if git("rev-parse", built + "^") != commit:
        die("the APKs were built from another commit")
    changed = git("diff", "--name-only", commit, built).splitlines()
    names = {abi: "dist/tgwsproxy-%s-%s-unsigned.apk" % (v, abi) for abi in ABIS}
    if sorted(changed) != sorted([*names.values(), "dist/SHA256SUMS"]):
        die("unexpected files: " + ", ".join(changed))
    sums = dict(reversed(l.split()) for l in git("show", built + ":dist/SHA256SUMS").splitlines())

    with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmp:
        tmp = Path(tmp)
        tree = tmp / "tree"
        git("worktree", "add", "-q", "--detach", str(tree), commit)
        try:
            (tree / "dist").mkdir()
            for abi, name in names.items():
                data = git("show", "%s:%s" % (built, name), binary=True)
                if hashlib.sha256(data).hexdigest() != sums[Path(name).name]:
                    die("SHA-256 of %s doesn't match" % name)
                src = tmp / Path(name).name
                src.write_bytes(data)
                info = subprocess.run([str(tools / "aapt2"), "dump", "badging", str(src)],
                                      capture_output=True, check=True).stdout.decode(errors="replace")
                if "name='%s'" % PACKAGE not in info or "versionName='%s'" % v not in info:
                    die("%s: wrong package or version" % name)
                if "application-debuggable" in info:
                    die("%s is a debug build" % name)
                out = tree / "dist" / ("tgwsproxy-%s-%s.apk" % (v, abi))
                subprocess.run([*signer, "sign", "--ks", props["KEYSTORE_FILE"], "--ks-key-alias", props["KEY_ALIAS"],
                                "--ks-pass", "env:TGWS_KS", "--key-pass", "env:TGWS_KEY",
                                "--v4-signing-enabled", "false", "--out", str(out), str(src)], check=True,
                               env={**os.environ, "TGWS_KS": props["KEYSTORE_PASSWORD"], "TGWS_KEY": props["KEY_PASSWORD"]})
                shown = subprocess.run([*signer, "verify", "--print-certs", str(out)],
                                       capture_output=True, check=True).stdout.decode()
                if cert not in shown:
                    die("%s is signed with another key" % out.name)
                (ROOT / "out").mkdir(exist_ok=True)
                (ROOT / "out" / out.name).write_bytes(out.read_bytes())
                print("signed %s, %.1f MB" % (out.name, out.stat().st_size / 1e6), flush=True)

            # 4. Send them back, GitHub makes the draft and deletes the branches.
            git("add", "-f", "dist", cwd=tree)
            git(*AUTHOR, "commit", "-q", "-m", "Signed APKs " + v, cwd=tree)
            signed = git("rev-parse", "HEAD", cwd=tree)
            git("push", "-q", remote, "HEAD:refs/heads/signed/" + v, cwd=tree)
        finally:
            git("worktree", "remove", "--force", str(tree), check=False)
    wait("GitHub is making the draft...", "draft.yml", signed,
         lambda: not remote_branch(remote, "signed/" + v), 15)
    print("Draft: https://github.com/%s/releases" % REPO)


if __name__ == "__main__":
    main()
