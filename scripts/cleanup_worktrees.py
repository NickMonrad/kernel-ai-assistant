#!/usr/bin/env python3
"""Clean up git worktrees for the kernel-ai-assistant repo.

Dry run by default: nothing is deleted unless --apply is given.
Managed roots (the only places this tool ever deletes from):
  ~/.paseo/worktrees/<project>/<name>   (every Paseo project dir)
  ~/.omp/wt/<name>
  <main checkout>/.claude/worktrees/<name>

Run through scripts/cleanup-worktrees.sh. `--self-test` runs the built-in tests
against a temporary repo with stub `gh` and `paseo` on PATH.
"""

import argparse
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time

GIB = 1024 ** 3
PR_FIELDS = "number,state,headRefName,headRefOid"
DONE_STATES = {"MERGED", "CLOSED"}
IGNORED_FILES = {"local.properties"}
ROOT_CACHE_DIRS = {".gradle", ".kotlin", ".cxx"}
# Only these KEEP reasons get their build output pruned (see scan/prune below).
GRADLE_PRUNE_WHY = {"no-pr", "open-pr", "uncommitted", "unpushed", "no-branch"}


def sh(cmd, cwd=None, timeout=None):
    try:
        p = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, timeout=timeout)
        return p.returncode, p.stdout, p.stderr
    except (OSError, subprocess.TimeoutExpired) as exc:
        return 127, "", str(exc)


def rp(path):
    return os.path.realpath(os.path.expanduser(path))


def inside(path, root):
    return path == root or path.startswith(root.rstrip(os.sep) + os.sep)


def parse_worktrees(porcelain_z):
    """Parse `git worktree list --porcelain -z` (NUL-separated fields, empty field ends a record)."""
    wts, cur = [], None
    for field in porcelain_z.split("\0"):
        if field == "":
            if cur:
                wts.append(cur)
                cur = None
            continue
        if field.startswith("worktree "):
            if cur:
                wts.append(cur)
            cur = {"path": field[len("worktree "):], "head": "", "branch": None,
                   "bare": False, "detached": False, "locked": False}
        elif cur is None:
            continue
        elif field.startswith("HEAD "):
            cur["head"] = field[5:]
        elif field.startswith("branch "):
            ref = field[len("branch "):]
            cur["branch"] = ref[len("refs/heads/"):] if ref.startswith("refs/heads/") else ref
        elif field == "bare":
            cur["bare"] = True
        elif field == "detached":
            cur["detached"] = True
        elif field.startswith("locked"):
            cur["locked"] = True
    if cur:
        wts.append(cur)
    return wts


def extract_json(text):
    """paseo prints warnings around its JSON; parse from the first line that works."""
    pos = 0
    for line in text.splitlines(keepends=True):
        if line[:1] in ("[", "{"):
            try:
                return json.loads(text[pos:])
            except ValueError:
                pass
        pos += len(line)
    return None


def find_paseo():
    override = os.environ.get("PASEO_BIN")
    if override:
        return override if os.access(override, os.X_OK) else None
    found = shutil.which("paseo")
    if found:
        return found
    for cand in glob.glob("/tmp/.mount_Paseo*/resources/bin/paseo"):
        if os.access(cand, os.X_OK):
            return cand
    return None


def load_agents(paseo):
    """Realpaths of the cwd of every non-archived agent. None if unknown (fail closed)."""
    if not paseo:
        return None
    data = None
    for attempt in range(2):  # one retry: a transient paseo failure must not hide a running agent
        rc, out, _ = sh([paseo, "ls", "-g", "--background", "--json"], timeout=120)
        data = extract_json(out) if rc == 0 else None
        if isinstance(data, list):
            break
        time.sleep(3)
    if not isinstance(data, list):
        return None
    cwds = []
    for a in data:
        if not isinstance(a, dict) or not a.get("cwd"):
            return None
        cwds.append(rp(a["cwd"]))
    return cwds


def load_workspaces(paseo):
    """{realpath(cwd): [workspaceId, ...]}. None if unknown (fail closed)."""
    if not paseo:
        return None
    rc, out, _ = sh([paseo, "workspace", "ls", "--json"], timeout=120)
    data = extract_json(out) if rc == 0 else None
    if not isinstance(data, list):
        return None
    ws = {}
    for w in data:
        if not isinstance(w, dict) or not w.get("cwd") or not w.get("workspaceId"):
            return None
        ws.setdefault(rp(w["cwd"]), []).append(w["workspaceId"])
    return ws


def live_cwds():
    """Realpaths of every readable process's cwd. None if /proc cannot be listed (fail closed)."""
    try:
        pids = [p for p in os.listdir("/proc") if p.isdigit()]
    except OSError:
        return None
    cwds = []
    for pid in pids:
        try:
            cwds.append(rp(os.readlink(f"/proc/{pid}/cwd")))
        except (FileNotFoundError, ProcessLookupError, PermissionError, OSError):
            # The process exited mid-scan, or belongs to another user and cannot be read.
            continue
    return cwds


def load_prs(main, limit):
    rc, out, err = sh(["gh", "pr", "list", "--state", "all", "--limit", str(limit),
                       "--json", PR_FIELDS], cwd=main, timeout=600)
    if rc != 0:
        return None, (err.strip() or "gh pr list failed")[:200]
    try:
        prs = json.loads(out)
    except ValueError:
        return None, "gh returned non-JSON output"
    if not isinstance(prs, list) or len(prs) >= limit:
        return None, f"gh returned {limit}+ PRs or bad data; raise --pr-limit"
    return prs, ""


def is_build_output(rel):
    """True for paths that are build or tool cache output (allowlist; everything else is kept)."""
    rel = rel.rstrip("/")
    parts = rel.split("/")
    if parts[-1] in IGNORED_FILES:
        return True
    if parts[0] in ROOT_CACHE_DIRS or ".cxx" in parts:  # .cxx is per-module NDK output
        return True
    if "__pycache__" in parts:
        return True
    for i, part in enumerate(parts):
        if part == "build" and "src" not in parts[:i]:
            return True
    return False


def git_state(path):
    """(ok, dirty, ignored). dirty: tracked changes or untracked files that are not build output.
    ignored: gitignored files outside the build-output allowlist. ok is False if git fails."""
    rc, out, _ = sh(["git", "-C", path, "status", "--porcelain", "-z",
                     "--untracked-files=all", "--ignored=matching"])
    if rc != 0:
        return False, [], []
    recs, i = out.split("\0"), 0
    dirty, ignored = [], []
    while i < len(recs):
        rec = recs[i]
        i += 1
        if len(rec) < 4:
            continue
        xy, p = rec[:2], rec[3:]
        if xy[0] in "RC" or xy[1] in "RC":
            i += 1  # rename/copy source path follows as its own record
        if xy == "!!":
            if not is_build_output(p):
                ignored.append(p)
        elif xy == "??":
            if not is_build_output(p):
                dirty.append(p)
        else:
            dirty.append(p)  # any tracked change, even under build/ or tools/build/
    return True, dirty, ignored


class Ctx:
    def __init__(self, main, prs, pr_error, agents, live, workspaces, roots, protect, cwd):
        self.main = main
        self.main_real = rp(main)
        self.pr_error = pr_error
        self.by_branch = {}
        for pr in prs or []:
            self.by_branch.setdefault(pr.get("headRefName"), []).append(pr)
        self.agents = agents        # list of realpaths, or None
        self.live = live            # list of realpaths, or None
        self.workspaces = workspaces  # {realpath: [id, ...]}, or None
        self.roots = roots          # [(label, realpath)]
        self.protect = [rp(p) for p in protect]
        self.cwd = cwd

    def root_for(self, rpath):
        for label, root in self.roots:
            if os.path.dirname(rpath) == root:
                return label
        return None


def discover_roots(main):
    roots = [("paseo", rp(d)) for d in sorted(glob.glob(os.path.join(os.path.expanduser("~/.paseo/worktrees"), "*")))
             if os.path.isdir(d)]
    roots.append(("omp", rp("~/.omp/wt")))
    roots.append(("claude", rp(os.path.join(main, ".claude", "worktrees"))))
    return roots


def build_context(main, args, paseo, cwd):
    return Ctx(main, *load_prs(main, args.pr_limit), load_agents(paseo), live_cwds(),
               load_workspaces(paseo), discover_roots(main), args.protect, cwd)


def classify(wt, ctx):
    path = wt["path"]
    rpath = rp(path)
    row = {"wt": wt, "path": path, "rpath": rpath, "branch": wt["branch"] or "(detached)",
           "head": wt["head"], "root": ctx.root_for(rpath), "pr": "-",
           "cls": "KEEP", "why": "", "reason": ""}

    def keep(why, reason):
        row["why"], row["reason"] = why, reason
        return row

    if wt["bare"]:
        return keep("other", "bare repository")
    if rpath == ctx.main_real:
        return keep("main", "main checkout")
    if not os.path.isdir(path):
        return keep("missing", "directory missing (git worktree prune will drop it)")
    if any(inside(rpath, p) or inside(p, rpath) for p in ctx.protect):
        return keep("protected", "--protect")
    if ctx.live is None:
        return keep("busy", "cannot read /proc to rule out a running process here")
    if any(inside(c, rpath) for c in ctx.live):
        return keep("busy", "a running process has its cwd in this worktree (this script counts)")
    if inside(ctx.cwd, rpath):
        return keep("self", "the script runs from this worktree")
    if ctx.agents is None:
        return keep("agent", "Paseo agent list unavailable; cannot rule out an active agent")
    if any(inside(c, rpath) for c in ctx.agents):
        return keep("agent", "a non-archived Paseo agent has this worktree as its cwd")
    if ctx.root_for(rpath) is None:
        return keep("outside", "outside the managed roots")
    if wt["locked"]:
        return keep("locked", "worktree is locked")
    if wt["detached"] or not wt["branch"]:
        return keep("no-branch", "detached HEAD, no branch")
    if ctx.pr_error:
        return keep("gh-error", "gh failed: " + ctx.pr_error)

    branch = wt["branch"]
    prs = list(ctx.by_branch.get(branch, []))
    suffix = re.match(r"^(.+)-\d+$", branch)
    if not prs and suffix:
        # A local -N suffix counts as the PR's branch only if the head SHA confirms it.
        prs = [p for p in ctx.by_branch.get(suffix.group(1), [])
               if p.get("headRefOid") == wt["head"]]
        if prs:
            row["suffix"] = True
    if not prs:
        return keep("no-pr", f"no PR for branch {branch}")
    row["pr"] = ", ".join(f"#{p['number']} {p['state']}" for p in prs)
    open_prs = [p for p in prs if p.get("state") not in DONE_STATES]
    if open_prs:
        return keep("open-pr", f"open PR {', '.join('#' + str(p['number']) for p in open_prs)}")

    ok, dirty, ignored = git_state(path)
    if not ok:
        return keep("git-error", "git status failed")
    if dirty:
        return keep("uncommitted", f"uncommitted changes, e.g. {dirty[0]} ({len(dirty)} entries)")
    if ignored:
        return keep("ignored", f"ignored files outside the build allowlist, e.g. {ignored[0]} "
                    f"({len(ignored)} entries)")

    oids = [p.get("headRefOid") or "" for p in prs]
    if not all(oids):
        return keep("gh-error", "PR has no head SHA")
    # Integration branches: main (production) always; dev (the next build) once it exists.
    bases = ["origin/main"]
    if sh(["git", "-C", path, "rev-parse", "--verify", "--quiet", "refs/remotes/origin/dev"])[0] == 0:
        bases.append("origin/dev")
    rc, out, err = sh(["git", "-C", path, "rev-list", "--count", wt["head"],
                       "--not", *bases, *oids])
    if rc != 0:
        return keep("git-error", f"cannot compare with {' or '.join(bases)} or the PR head: "
                    + err.strip()[:120])
    unpushed = int(out.strip() or 0)
    if unpushed:
        return keep("unpushed", f"{unpushed} commit(s) not on {' or '.join(bases)} or the PR head")

    why_extra = " (-N suffix confirmed by SHA)" if row.get("suffix") else ""
    row.update(cls="REMOVABLE", why="done-pr",
               reason=f"PR {row['pr']}; clean; nothing unpushed{why_extra}")
    return row


def du_bytes(path):
    rc, out, _ = sh(["du", "-sb", "--", path], timeout=900)
    if not out.strip():
        return None
    try:
        return int(out.split()[0])
    except (ValueError, IndexError):
        return None


def scan_build_output(rpath, cutoff):
    """Return (build dirs to prune, recent). recent: a source file changed, or a build dir or any
    directory under one changed, at or after cutoff (a build in progress)."""
    targets, recent = [], False
    for dirpath, dirnames, filenames in os.walk(rpath):
        descend = []
        for d in dirnames:
            full = os.path.join(dirpath, d)
            if d == ".git":
                continue
            if dirpath == rpath and d == ".gradle":
                targets.append(full)
                continue
            if d == "build" and "src" not in os.path.relpath(dirpath, rpath).split(os.sep):
                targets.append(full)
                continue
            descend.append(d)
        dirnames[:] = descend
        if not recent:
            for f in filenames:
                if f == ".git":
                    continue
                try:
                    if os.lstat(os.path.join(dirpath, f)).st_mtime >= cutoff:
                        recent = True
                        break
                except OSError:
                    pass
    for target in targets:
        if recent:
            break
        for dirpath, _, _ in os.walk(target):
            try:
                if os.lstat(dirpath).st_mtime >= cutoff:
                    recent = True
                    break
            except OSError:
                pass
    return targets, recent


def safe_target(rpath, target):
    rt = rp(target)
    return rt != rpath and inside(rt, rpath) and os.path.basename(rt) != ".git"


def remove_worktree(row, ctx, paseo):
    path, rpath = row["path"], row["rpath"]
    if ctx.root_for(rpath) is None or rpath == ctx.main_real:
        return False, "refused: not under a managed root"
    if row["root"] == "paseo":
        if ctx.workspaces is None or not paseo:
            return False, "Paseo workspace list unavailable; kept"
        for wsid in ctx.workspaces.get(rpath, []):
            rc, _, err = sh([paseo, "workspace", "archive", wsid], timeout=600)
            if rc != 0:
                return False, f"archive {wsid} failed; kept ({err.strip()[:100]})"
    if os.path.exists(path):
        rc, _, err = sh(["git", "-C", ctx.main, "worktree", "remove", path], timeout=900)
        if rc != 0:
            return False, "git worktree remove failed: " + err.strip()[:200]
    return True, "removed"


def fmt_gib(n):
    return f"{(n or 0) / GIB:.2f}"


def print_rows(rows):
    print(f"{'CLASS':<10}{'GiB':>7}  {'PR':<24}{'BRANCH':<32}PATH")
    for r in rows:
        print(f"{r['cls']:<10}{fmt_gib(r['size']):>7}  {r['pr'][:23]:<24}{r['branch'][:31]:<32}{r['path']}")
        print(f"{'':<10}{'':>7}  {r['why']}: {r['reason']}")


def run(argv):
    ap = argparse.ArgumentParser(description="Clean up git worktrees (dry run unless --apply).")
    ap.add_argument("--apply", action="store_true", help="actually delete (default: dry run)")
    ap.add_argument("--gradle-stop", action="store_true", help="run ./gradlew --stop in the main checkout")
    ap.add_argument("--stale-hours", type=float, default=24.0,
                    help="prune build output of kept worktrees untouched this long (default 24)")
    ap.add_argument("--protect", action="append", default=[], metavar="PATH",
                    help="never touch this path or any worktree under or over it (repeatable)")
    ap.add_argument("--main", help="main checkout (default: the repo containing the cwd)")
    ap.add_argument("--pr-limit", type=int, default=3000, help="PRs to load from gh (default 3000)")
    ap.add_argument("--json", action="store_true", help="print JSON instead of the table")
    ap.add_argument("--self-test", action="store_true", help="run the built-in tests and exit")
    args = ap.parse_args(argv)
    if args.self_test:
        return self_test()

    cwd = rp(os.getcwd())
    main = args.main
    if not main:
        rc, out, err = sh(["git", "-C", cwd, "rev-parse", "--git-common-dir"])
        if rc != 0:
            print(f"not inside a git repository: {err.strip()}", file=sys.stderr)
            return 2
        main = os.path.dirname(os.path.realpath(os.path.join(cwd, out.strip())))
    rc, out, err = sh(["git", "-C", main, "worktree", "list", "--porcelain", "-z"])
    if rc != 0:
        print(f"git worktree list failed in {main}: {err.strip()}", file=sys.stderr)
        return 2

    say = (lambda *a, **k: None) if args.json else print
    paseo = find_paseo()
    ctx = build_context(main, args, paseo, cwd)
    if ctx.agents is None:
        say("WARNING: Paseo agent list unavailable; every worktree is kept.")
    if ctx.live is None:
        say("WARNING: /proc unreadable; every worktree is kept.")
    if ctx.pr_error:
        say(f"WARNING: gh failed ({ctx.pr_error}); every worktree is kept.")

    if args.gradle_stop:
        gradlew = os.path.join(main, "gradlew")
        if os.path.exists(gradlew):
            rc, _, err = sh([gradlew, "--stop"], cwd=main, timeout=300)
            say(f"gradlew --stop: {'ok' if rc == 0 else 'failed: ' + err.strip()[:120]}")
        else:
            say("gradlew --stop skipped: no gradlew in the main checkout")

    rows = [classify(w, ctx) for w in parse_worktrees(out)]
    cutoff = time.time() - args.stale_hours * 3600
    for r in rows:
        r["size"] = (du_bytes(r["rpath"]) if os.path.isdir(r["path"]) else 0) or 0
        r["gradle_targets"], r["gradle_bytes"] = [], 0
        if r["cls"] == "KEEP" and r["why"] in GRADLE_PRUNE_WHY and r["root"] is not None:
            targets, recent = scan_build_output(r["rpath"], cutoff)
            if targets and not recent:
                r["gradle_targets"] = targets
                r["gradle_bytes"] = sum(du_bytes(t) or 0 for t in targets)

    removable = [r for r in rows if r["cls"] == "REMOVABLE"]
    kept = [r for r in rows if r["cls"] == "KEEP"]
    prune_rows = [r for r in rows if r["gradle_targets"]]
    actions = []
    reclaimed = 0

    if args.apply:
        for r in removable:
            # Re-check right before each removal: agents, processes and PRs may have changed.
            fresh = build_context(main, args, paseo, cwd)
            again = classify(r["wt"], fresh)
            if again["cls"] != "REMOVABLE":
                msg = f"skipped, now {again['why']}: {again['reason']}"
                actions.append({"path": r["path"], "action": "remove", "ok": False, "msg": msg})
                say(f"skipped: {r['path']} ({msg})")
                continue
            ok, msg = remove_worktree(r, fresh, paseo)
            actions.append({"path": r["path"], "action": "remove", "ok": ok, "msg": msg})
            say(f"{'removed' if ok else 'FAILED'}: {r['path']} ({msg})")
            if ok:
                reclaimed += r["size"]
        sh(["git", "-C", main, "worktree", "prune"])

        fresh = build_context(main, args, paseo, cwd)
        for r in prune_rows:
            again = classify(r["wt"], fresh)
            if again["cls"] != "KEEP" or again["why"] not in GRADLE_PRUNE_WHY or again["root"] is None:
                continue
            targets, recent = scan_build_output(r["rpath"], time.time() - args.stale_hours * 3600)
            if recent:
                continue
            for t in targets:
                if safe_target(r["rpath"], t) and os.path.exists(t):
                    size = du_bytes(t) or 0
                    shutil.rmtree(t, ignore_errors=True)
                    reclaimed += size
                    actions.append({"path": t, "action": "gradle-prune", "ok": True, "msg": ""})

    summary = {
        "mode": "apply" if args.apply else "dry-run",
        "removable": {"count": len(removable), "gib": sum(r["size"] for r in removable) / GIB},
        "keep_by_reason": {},
        "prunable_build": {"count": len(prune_rows),
                           "gib": sum(r["gradle_bytes"] for r in prune_rows) / GIB},
    }
    for r in kept:
        summary["keep_by_reason"][r["why"]] = summary["keep_by_reason"].get(r["why"], 0) + 1
    summary["reclaimable_gib"] = summary["removable"]["gib"] + summary["prunable_build"]["gib"]

    if args.json:
        public = [{k: v for k, v in r.items() if k not in ("wt",)} for r in rows]
        print(json.dumps({"worktrees": public, "summary": summary, "actions": actions}, indent=2))
        return 0

    print_rows(rows)
    print()
    if not args.apply:
        print("DRY RUN: nothing was deleted. Re-run with --apply to delete.")
    print(f"REMOVABLE: {summary['removable']['count']} worktree(s), "
          f"{summary['removable']['gib']:.2f} GiB")
    print("KEEP by reason: " + (", ".join(f"{k}={v}" for k, v in sorted(summary['keep_by_reason'].items()))
                                 or "none"))
    print(f"Build output prunable in kept worktrees (untouched {args.stale_hours:g}h+): "
          f"{summary['prunable_build']['gib']:.2f} GiB in {summary['prunable_build']['count']} worktree(s)")
    print(f"Total reclaimable: {summary['reclaimable_gib']:.2f} GiB")
    if args.apply:
        print(f"Applied: about {reclaimed / GIB:.2f} GiB reclaimed")
    return 0


# ---------------------------------------------------------------- self-test

def self_test():
    failures, checks = [], 0

    def check(cond, msg):
        nonlocal checks
        checks += 1
        if not cond:
            failures.append(msg)

    tmp = tempfile.mkdtemp(prefix="cleanup-wt-test-")
    procs = []
    try:
        home = os.path.join(tmp, "home")
        bindir = os.path.join(tmp, "bin")
        os.makedirs(home)
        os.makedirs(bindir)
        origin = os.path.join(tmp, "origin.git")
        main = os.path.join(tmp, "main")
        ident = dict(GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@example.com",
                     GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t@example.com")

        def g(cwd, *args):
            p = subprocess.run(["git", "-c", "commit.gpgsign=false", *args], cwd=cwd,
                               capture_output=True, text=True, env=dict(os.environ, **ident))
            if p.returncode:
                raise RuntimeError(f"git {' '.join(args)} failed: {p.stderr}")
            return p.stdout.strip()

        def write(path, text="x\n"):
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w") as fh:
                fh.write(text)

        def age(path, when, dirs=True):
            for dp, dns, fns in os.walk(path):
                dns[:] = [d for d in dns if d != ".git"]
                for f in fns:
                    if f != ".git":
                        os.utime(os.path.join(dp, f), (when, when))
                if dirs:
                    os.utime(dp, (when, when))

        g(tmp, "init", "-q", "--bare", origin)
        g(tmp, "init", "-q", "-b", "main", main)
        write(os.path.join(main, "README.md"))
        write(os.path.join(main, ".gitignore"),
              "build/\n.gradle/\n.kotlin/\n.cxx/\nlocal.properties\n*.wav\n*.jks\n")
        g(main, "add", ".")
        g(main, "commit", "-q", "-m", "init")
        g(main, "remote", "add", "origin", origin)
        g(main, "push", "-q", "origin", "main")
        base = g(main, "rev-parse", "HEAD")

        gh_json = os.path.join(tmp, "prs.json")
        agents_json = os.path.join(tmp, "agents.json")
        ws_json = os.path.join(tmp, "ws.json")
        archive_log = os.path.join(tmp, "archive.log")
        gh_stub = os.path.join(bindir, "gh")
        paseo_stub = os.path.join(bindir, "paseo-stub")
        with open(gh_stub, "w") as fh:
            fh.write('#!/bin/sh\nif [ -n "$FAKE_GH_FAIL" ]; then echo "simulated" >&2; exit 1; fi\n'
                     'cat "$FAKE_GH_JSON"\n')
        with open(paseo_stub, "w") as fh:
            fh.write('#!/bin/sh\ncase "$1 $2" in\n'
                     '  "workspace ls") cat "$FAKE_PASEO_WS" ;;\n'
                     '  "workspace archive") echo "$3" >> "$FAKE_ARCHIVE_LOG"; '
                     '[ "$3" = "$FAKE_ARCHIVE_FAIL" ] && exit 1; exit 0 ;;\n'
                     '  "ls "*) [ -n "$FAKE_PASEO_FAIL" ] && exit 1; cat "$FAKE_PASEO_AGENTS" ;;\n'
                     '  *) exit 1 ;;\nesac\n')
        for p in (gh_stub, paseo_stub):
            os.chmod(p, 0o755)

        omp = os.path.join(home, ".omp", "wt")
        paseo_root = os.path.join(home, ".paseo", "worktrees", "2qmexue6")
        paseo_other = os.path.join(home, ".paseo", "worktrees", "other-proj")
        claude_root = os.path.join(main, ".claude", "worktrees")
        outside = os.path.join(tmp, "outside")

        def add_wt(path, branch, commit=True):
            g(main, "worktree", "add", "-q", "-b", branch, path, base)
            if commit:
                write(os.path.join(path, "f.txt"), branch + "\n")
                g(path, "add", "-A")
                g(path, "commit", "-q", "-m", branch)
            return g(path, "rev-parse", "HEAD")

        heads = {}
        heads["merged-clean"] = add_wt(os.path.join(omp, "merged-clean"), "chore/merged-clean")
        heads["open-pr"] = add_wt(os.path.join(omp, "open-pr"), "fix/open-pr")
        heads["no-pr"] = add_wt(os.path.join(omp, "no-pr"), "feat/no-pr")
        heads["dirty"] = add_wt(os.path.join(omp, "dirty"), "chore/dirty")
        write(os.path.join(omp, "dirty", "app", "src", "main", "Foo.kt"))
        heads["buildonly"] = add_wt(os.path.join(omp, "buildonly"), "chore/buildonly")
        for rel in ("app/build/out.bin", "local.properties", ".gradle/x.txt", "core/memory/.cxx/a.o"):
            write(os.path.join(omp, "buildonly", rel))
        heads["ignored-private"] = add_wt(os.path.join(omp, "ignored-private"), "chore/ignored-private")
        write(os.path.join(omp, "ignored-private", "scripts", "private-acoustic-fixtures", "clip.wav"))
        write(os.path.join(omp, "ignored-private", "signing.jks"))
        write(os.path.join(omp, "ignored-private", "app", "src", "build", "Foo.kt"))
        heads["tracked-build"] = add_wt(os.path.join(omp, "tracked-build"), "chore/tracked-build")
        tb = os.path.join(omp, "tracked-build")
        write(os.path.join(tb, "tools", "build", "x.sh"), "echo 1\n")
        g(tb, "add", "-f", "tools/build/x.sh")
        g(tb, "commit", "-q", "-m", "tool")
        heads["tracked-build"] = g(tb, "rev-parse", "HEAD")
        write(os.path.join(tb, "tools", "build", "x.sh"), "echo 2\n")  # tracked, modified
        heads["busy-live"] = add_wt(os.path.join(omp, "busy-live"), "chore/busy-live")
        heads["unpushed"] = add_wt(os.path.join(omp, "unpushed"), "chore/unpushed")
        unpushed_old = heads["unpushed"]
        write(os.path.join(omp, "unpushed", "g.txt"))
        g(os.path.join(omp, "unpushed"), "add", "-A")
        g(os.path.join(omp, "unpushed"), "commit", "-q", "-m", "extra")
        heads["unpushed"] = g(os.path.join(omp, "unpushed"), "rev-parse", "HEAD")
        heads["empty"] = add_wt(os.path.join(omp, "empty"), "chore/empty", commit=False)
        heads["suffix-ok"] = add_wt(os.path.join(omp, "suffix-ok"), "feat/suffix-2")
        heads["suffix-bad"] = add_wt(os.path.join(omp, "suffix-bad"), "feat/suffixbad-3")
        heads["space name"] = add_wt(os.path.join(omp, "space name"), "chore/space")
        heads["protected"] = add_wt(os.path.join(omp, "protected"), "chore/protected")
        heads["reused"] = add_wt(os.path.join(omp, "reused"), "chore/reused")
        heads["paseo-clean"] = add_wt(os.path.join(paseo_root, "paseo-clean"), "chore/paseo-clean")
        heads["paseo-agent"] = add_wt(os.path.join(paseo_root, "paseo-agent"), "chore/paseo-agent")
        heads["paseo-archfail"] = add_wt(os.path.join(paseo_root, "paseo-archfail"), "chore/paseo-archfail")
        heads["paseo-other"] = add_wt(os.path.join(paseo_other, "paseo-other"), "chore/paseo-other")
        heads["claude-clean"] = add_wt(os.path.join(claude_root, "claude-clean"), "chore/claude-clean")
        heads["outside-wt"] = add_wt(os.path.join(outside, "outside-wt"), "chore/outside")
        heads["locked-wt"] = add_wt(os.path.join(omp, "locked-wt"), "chore/locked")
        g(main, "worktree", "lock", os.path.join(omp, "locked-wt"))
        heads["build-active"] = add_wt(os.path.join(omp, "build-active"), "feat/build-active")

        # Build output. no-pr is a prune target; build-active has an old file but a fresh dir (build
        # in progress); outside-wt and locked-wt must never be pruned.
        for name in ("no-pr", "outside-wt", "locked-wt"):
            wt_path = os.path.join(omp, name) if name != "outside-wt" else os.path.join(outside, name)
            write(os.path.join(wt_path, "app", "build", "intermediates", "x.bin"))
            write(os.path.join(wt_path, ".gradle", "cache.bin"))
            age(wt_path, time.time() - 3 * 86400, dirs=True)
        write(os.path.join(omp, "build-active", "app", "build", "tmp", "x.bin"))
        age(os.path.join(omp, "build-active"), time.time() - 3 * 86400, dirs=False)
        os.utime(os.path.join(omp, "build-active", "app", "build", "tmp", "x.bin"),
                 (time.time() - 3 * 86400,) * 2)

        # Live process with its cwd in busy-live.
        procs.append(subprocess.Popen(["sleep", "300"], cwd=os.path.join(omp, "busy-live")))

        prs = [
            {"number": 1, "state": "MERGED", "headRefName": "chore/merged-clean", "headRefOid": heads["merged-clean"]},
            {"number": 2, "state": "OPEN", "headRefName": "fix/open-pr", "headRefOid": heads["open-pr"]},
            {"number": 3, "state": "MERGED", "headRefName": "chore/dirty", "headRefOid": heads["dirty"]},
            {"number": 4, "state": "MERGED", "headRefName": "chore/buildonly", "headRefOid": heads["buildonly"]},
            {"number": 5, "state": "MERGED", "headRefName": "chore/unpushed", "headRefOid": unpushed_old},
            {"number": 6, "state": "MERGED", "headRefName": "chore/other-name", "headRefOid": base},
            {"number": 7, "state": "MERGED", "headRefName": "feat/suffix", "headRefOid": heads["suffix-ok"]},
            {"number": 8, "state": "MERGED", "headRefName": "feat/suffixbad", "headRefOid": base},
            {"number": 9, "state": "MERGED", "headRefName": "chore/space", "headRefOid": heads["space name"]},
            {"number": 10, "state": "MERGED", "headRefName": "chore/protected", "headRefOid": heads["protected"]},
            {"number": 11, "state": "MERGED", "headRefName": "chore/paseo-clean", "headRefOid": heads["paseo-clean"]},
            {"number": 12, "state": "MERGED", "headRefName": "chore/paseo-agent", "headRefOid": heads["paseo-agent"]},
            {"number": 13, "state": "MERGED", "headRefName": "chore/claude-clean", "headRefOid": heads["claude-clean"]},
            {"number": 14, "state": "MERGED", "headRefName": "chore/outside", "headRefOid": heads["outside-wt"]},
            {"number": 15, "state": "MERGED", "headRefName": "chore/ignored-private", "headRefOid": heads["ignored-private"]},
            {"number": 16, "state": "MERGED", "headRefName": "chore/tracked-build", "headRefOid": heads["tracked-build"]},
            {"number": 17, "state": "MERGED", "headRefName": "chore/busy-live", "headRefOid": heads["busy-live"]},
            {"number": 18, "state": "MERGED", "headRefName": "chore/locked", "headRefOid": heads["locked-wt"]},
            {"number": 19, "state": "MERGED", "headRefName": "chore/paseo-archfail", "headRefOid": heads["paseo-archfail"]},
            {"number": 20, "state": "MERGED", "headRefName": "chore/paseo-other", "headRefOid": heads["paseo-other"]},
            {"number": 21, "state": "CLOSED", "headRefName": "chore/reused", "headRefOid": heads["reused"]},
            {"number": 22, "state": "OPEN", "headRefName": "chore/reused", "headRefOid": heads["reused"]},
        ]
        with open(gh_json, "w") as fh:
            json.dump(prs, fh)
        with open(agents_json, "w") as fh:
            json.dump([{"cwd": os.path.join(paseo_root, "paseo-agent")}], fh)
        with open(ws_json, "w") as fh:
            json.dump([
                {"workspaceId": "wks_test", "cwd": os.path.join(paseo_root, "paseo-clean")},
                {"workspaceId": "wks_test2", "cwd": os.path.join(paseo_root, "paseo-clean")},
                {"workspaceId": "wks_fail", "cwd": os.path.join(paseo_root, "paseo-archfail")},
            ], fh)

        env = dict(os.environ, HOME=home, PATH=bindir + os.pathsep + os.environ.get("PATH", ""),
                   PASEO_BIN=paseo_stub, FAKE_GH_JSON=gh_json, FAKE_PASEO_AGENTS=agents_json,
                   FAKE_PASEO_WS=ws_json, FAKE_ARCHIVE_LOG=archive_log, FAKE_ARCHIVE_FAIL="wks_fail")
        for k in ("FAKE_GH_FAIL", "FAKE_PASEO_FAIL"):
            env.pop(k, None)
        me = os.environ.get("CLEANUP_UNDER_TEST", os.path.abspath(__file__))

        def run_script(args, cwd, extra_env=None):
            return subprocess.run([sys.executable, me, *args], cwd=cwd,
                                  env=dict(env, **(extra_env or {})), capture_output=True, text=True)

        def by_name(rows):
            return {os.path.basename(r["path"]): r for r in rows}

        def dry(extra_args=(), cwd=None, extra_env=None):
            p = run_script(["--json", "--main", main, *extra_args], cwd or main, extra_env)
            if p.returncode != 0:
                failures.append(f"dry run exit {p.returncode}: {p.stderr[-300:]}")
                return None
            return json.loads(p.stdout)

        # 1. Dry run classification.
        data = dry(["--protect", os.path.join(omp, "protected")])
        rows = by_name(data["worktrees"]) if data else {}
        expect = {
            "merged-clean": ("REMOVABLE", "done-pr"),
            "open-pr": ("KEEP", "open-pr"),
            "no-pr": ("KEEP", "no-pr"),
            "dirty": ("KEEP", "uncommitted"),
            "buildonly": ("REMOVABLE", "done-pr"),
            "ignored-private": ("KEEP", "ignored"),
            "tracked-build": ("KEEP", "uncommitted"),
            "busy-live": ("KEEP", "busy"),
            "unpushed": ("KEEP", "unpushed"),
            "empty": ("KEEP", "no-pr"),
            "suffix-ok": ("REMOVABLE", "done-pr"),
            "suffix-bad": ("KEEP", "no-pr"),
            "space name": ("REMOVABLE", "done-pr"),
            "protected": ("KEEP", "protected"),
            "reused": ("KEEP", "open-pr"),
            "paseo-clean": ("REMOVABLE", "done-pr"),
            "paseo-agent": ("KEEP", "agent"),
            "paseo-other": ("REMOVABLE", "done-pr"),
            "claude-clean": ("REMOVABLE", "done-pr"),
            "outside-wt": ("KEEP", "outside"),
            "locked-wt": ("KEEP", "locked"),
            "build-active": ("KEEP", "no-pr"),
            os.path.basename(main): ("KEEP", "main"),
        }
        for name, (cls, why) in expect.items():
            r = rows.get(name)
            check(r is not None and r["cls"] == cls and r["why"] == why,
                  f"{name}: expected {cls}/{why}, got {r and (r['cls'], r['why'], r['reason'])}")
        check(rows.get("buildonly", {}).get("cls") == "REMOVABLE" and rows.get("buildonly", {}).get("why") == "done-pr",
              "nested .cxx build output is allowlisted")
        check("-N suffix" in rows.get("suffix-ok", {}).get("reason", ""),
              "suffix-ok reason should mention the -N suffix confirmation")
        check(rows.get("no-pr", {}).get("gradle_bytes", 0) > 0,
              "no-pr should report prunable build output")
        check(rows.get("build-active", {}).get("gradle_bytes", 1) == 0,
              "a build in progress (fresh dir under build/) must not be pruned")
        check(rows.get("outside-wt", {}).get("gradle_bytes", 1) == 0,
              "outside-root worktree must never be pruned")
        check(rows.get("locked-wt", {}).get("gradle_bytes", 1) == 0,
              "locked worktree must never be pruned")
        check(rows.get("open-pr", {}).get("gradle_bytes", 0) == 0,
              "open-pr worktree was modified recently: its build output must not be pruned")
        check(rows.get("paseo-agent", {}).get("gradle_bytes", 1) == 0,
              "an agent-owned worktree must not be pruned")
        check(os.path.isdir(os.path.join(omp, "merged-clean")), "dry run deleted a worktree")
        check(data is not None and data["summary"].get("mode") == "dry-run", "summary should say dry-run")

        # 2. Running from a worktree keeps it (self).
        d2 = dry(cwd=os.path.join(omp, "merged-clean"))
        r2 = by_name(d2["worktrees"]) if d2 else {}
        check(r2.get("merged-clean", {}).get("why") in ("busy", "self"),
              "worktree the script runs from must be kept (busy: the script's own process)")

        # 3. --protect on a parent directory protects the worktrees under it.
        d3 = dry(["--protect", omp])
        r3 = by_name(d3["worktrees"]) if d3 else {}
        check(r3.get("merged-clean", {}).get("why") == "protected",
              "--protect on a parent dir must protect worktrees under it")

        # 4. Paseo failure keeps worktrees on every root (omp included).
        d4 = dry(extra_env={"FAKE_PASEO_FAIL": "1"})
        r4 = by_name(d4["worktrees"]) if d4 else {}
        check(r4.get("merged-clean", {}).get("why") == "agent",
              "paseo failure must keep an omp worktree")
        check(not any(r["cls"] == "REMOVABLE" for r in (d4["worktrees"] if d4 else [])),
              "paseo failure must keep every worktree")

        # 5. gh failure keeps everything.
        d5 = dry(extra_env={"FAKE_GH_FAIL": "1"})
        check(d5 is not None and d5["worktrees"] and not any(r["cls"] == "REMOVABLE" for r in d5["worktrees"]),
              "gh failure must keep every worktree")

        # 6. Apply: removes REMOVABLE only, prunes stale build output only.
        p = run_script(["--apply", "--main", main, "--protect", os.path.join(omp, "protected")], main)
        check(p.returncode == 0, f"apply exit {p.returncode}: {p.stderr[-300:]}")
        removed = {
            "merged-clean": os.path.join(omp, "merged-clean"),
            "buildonly": os.path.join(omp, "buildonly"),
            "suffix-ok": os.path.join(omp, "suffix-ok"),
            "space name": os.path.join(omp, "space name"),
            "paseo-clean": os.path.join(paseo_root, "paseo-clean"),
            "paseo-other": os.path.join(paseo_other, "paseo-other"),
            "claude-clean": os.path.join(claude_root, "claude-clean"),
        }
        for name, path in removed.items():
            check(not os.path.exists(path), f"apply should remove {name}")
        kept_dirs = [os.path.join(omp, n) for n in (
            "open-pr", "dirty", "unpushed", "no-pr", "protected", "ignored-private", "tracked-build",
            "busy-live", "reused", "locked-wt", "build-active")]
        kept_dirs += [os.path.join(paseo_root, "paseo-agent"), os.path.join(paseo_root, "paseo-archfail"),
                      os.path.join(outside, "outside-wt")]
        for path in kept_dirs:
            check(os.path.isdir(path), f"apply must keep {os.path.relpath(path, tmp)}")
        check(not os.path.exists(os.path.join(omp, "no-pr", "app", "build")), "no-pr app/build should be pruned")
        check(not os.path.exists(os.path.join(omp, "no-pr", ".gradle")), "no-pr .gradle should be pruned")
        check(os.path.isdir(os.path.join(omp, "build-active", "app", "build")), "build-active build must survive")
        check(os.path.isdir(os.path.join(outside, "outside-wt", "app", "build")), "outside build must survive")
        check(os.path.isdir(os.path.join(omp, "locked-wt", "app", "build")), "locked build must survive")
        check(os.path.exists(os.path.join(omp, "no-pr", ".git")), "no-pr must keep its git link")
        check(os.path.isfile(os.path.join(omp, "dirty", "app", "src", "main", "Foo.kt")),
              "uncommitted source must survive")
        check(os.path.isfile(os.path.join(omp, "ignored-private", "signing.jks")),
              "ignored private file (.jks) must survive")
        check(os.path.isfile(os.path.join(omp, "ignored-private", "scripts", "private-acoustic-fixtures", "clip.wav")),
              "ignored private file (.wav) must survive")
        check(os.path.isfile(os.path.join(omp, "tracked-build", "tools", "build", "x.sh")),
              "modified tracked file under tools/build must survive")
        archived = open(archive_log).read().split() if os.path.exists(archive_log) else []
        check("wks_test" in archived and "wks_test2" in archived,
              f"every workspace id for a cwd must be archived, got {archived}")
        check("wks_fail" in archived and os.path.isdir(os.path.join(paseo_root, "paseo-archfail")),
              "a failed archive must keep the worktree (no git remove fallback)")
        listing = g(main, "worktree", "list", "--porcelain")
        check(os.path.join(omp, "merged-clean") not in listing,
              "git registration of removed worktree remains")
        # Branches survive worktree removal.
        check(g(main, "branch", "--list", "chore/merged-clean").strip() != "",
              "removing a worktree must not delete its branch")
    finally:
        for pr in procs:
            pr.kill()
        shutil.rmtree(tmp, ignore_errors=True)

    if failures:
        print(f"self-test FAILED ({len(failures)} of {checks} checks):")
        for f in failures:
            print("  - " + f)
        return 1
    print(f"self-test passed ({checks} checks)")
    return 0


if __name__ == "__main__":
    sys.exit(run(sys.argv[1:]))
