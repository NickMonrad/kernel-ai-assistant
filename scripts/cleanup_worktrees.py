#!/usr/bin/env python3
"""Clean up git worktrees for the kernel-ai-assistant repo.

Dry run by default: nothing is deleted unless --apply is given.
Managed roots (the only places this tool ever deletes from):
  ~/.paseo/worktrees/2qmexue6/<name>
  ~/.omp/wt/<name>
  <main checkout>/.claude/worktrees/<name>

Run through scripts/cleanup-worktrees.sh. `--self-test` runs the built-in tests
against a temporary repo with a stub `gh` and a stub `paseo` on PATH.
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
CACHE_DIRS = {".gradle", ".kotlin"}
IGNORED_FILES = {"local.properties"}
DONE_STATES = {"MERGED", "CLOSED"}
NEVER_PRUNE = {"main", "self", "protected", "agent"}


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


def parse_worktrees(porcelain):
    wts, cur = [], None
    for line in porcelain.splitlines():
        if not line:
            if cur:
                wts.append(cur)
                cur = None
            continue
        if line.startswith("worktree "):
            if cur:
                wts.append(cur)
            cur = {"path": line[len("worktree "):], "head": "", "branch": None,
                   "bare": False, "detached": False, "locked": False}
        elif cur is None:
            continue
        elif line.startswith("HEAD "):
            cur["head"] = line[5:]
        elif line.startswith("branch "):
            ref = line[len("branch "):]
            cur["branch"] = ref[len("refs/heads/"):] if ref.startswith("refs/heads/") else ref
        elif line == "bare":
            cur["bare"] = True
        elif line == "detached":
            cur["detached"] = True
        elif line.startswith("locked"):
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
    """Realpaths of cwd for every non-archived agent, or None if unknown (fail closed)."""
    if not paseo:
        return None
    rc, out, _ = sh([paseo, "ls", "-g", "--background", "--json"], timeout=120)
    data = extract_json(out) if rc == 0 else None
    if not isinstance(data, list):
        return None
    return [rp(a["cwd"]) for a in data if isinstance(a, dict) and a.get("cwd")]


def load_workspaces(paseo):
    """{realpath(cwd): workspaceId} for Paseo workspaces, or None if unknown."""
    if not paseo:
        return None
    rc, out, _ = sh([paseo, "workspace", "ls", "--json"], timeout=120)
    data = extract_json(out) if rc == 0 else None
    if not isinstance(data, list):
        return None
    return {rp(w["cwd"]): w["workspaceId"] for w in data
            if isinstance(w, dict) and w.get("cwd") and w.get("workspaceId")}


def load_prs(main, limit):
    rc, out, err = sh(["gh", "pr", "list", "--state", "all", "--limit", str(limit),
                       "--json", PR_FIELDS], cwd=main, timeout=600)
    if rc != 0:
        return None, (err.strip() or "gh pr list failed")[:200]
    try:
        prs = json.loads(out)
    except ValueError:
        return None, "gh returned non-JSON output"
    if len(prs) >= limit:
        return None, f"gh returned {limit}+ PRs; raise --pr-limit"
    return prs, ""


def is_build_output(rel):
    parts = rel.split("/")
    if parts[-1] in IGNORED_FILES:
        return True
    for i, part in enumerate(parts[:-1]):
        if part in CACHE_DIRS:
            return True
        if part == "build" and "src" not in parts[:i]:
            return True
    return False


def dirty_paths(path):
    """(ok, changed paths that are not build output). ok is False if git status fails."""
    rc, out, _ = sh(["git", "-C", path, "status", "--porcelain", "-z", "--untracked-files=all"])
    if rc != 0:
        return False, []
    recs, i, paths = out.split("\0"), 0, []
    while i < len(recs):
        rec = recs[i]
        i += 1
        if len(rec) < 4:
            continue
        if rec[0] in "RC" or rec[1] in "RC":
            i += 1  # the rename/copy source path follows as its own record
        paths.append(rec[3:])
    return True, [p for p in paths if not is_build_output(p)]


class Ctx:
    def __init__(self, main, prs, pr_error, agents, workspaces, roots, protect, cwd):
        self.main = main
        self.main_real = rp(main)
        self.pr_error = pr_error
        self.by_branch = {}
        for pr in prs or []:
            self.by_branch.setdefault(pr.get("headRefName"), []).append(pr)
        self.agents = agents
        self.workspaces = workspaces
        self.roots = roots  # [(label, realpath)]
        self.protect = [rp(p) for p in protect]
        self.cwd = cwd

    def root_for(self, rpath):
        for label, root in self.roots:
            if os.path.dirname(rpath) == root:
                return label
        return None


def classify(wt, ctx):
    path = wt["path"]
    rpath = rp(path)
    row = {"path": path, "rpath": rpath, "branch": wt["branch"] or "(detached)",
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
    if inside(ctx.cwd, rpath):
        return keep("self", "the script runs from this worktree")
    if any(inside(p, rpath) or rpath == p for p in ctx.protect):
        return keep("protected", "path given with --protect")
    if row["root"] is None:
        return keep("outside", "outside the managed roots")
    if wt["locked"]:
        return keep("locked", "worktree is locked")
    if ctx.agents is None and row["root"] == "paseo":
        return keep("agent", "Paseo CLI unavailable or failed; cannot rule out an active agent")
    if ctx.agents and any(inside(c, rpath) for c in ctx.agents):
        return keep("agent", "a non-archived Paseo agent has this worktree as its cwd")
    if wt["detached"] or not wt["branch"]:
        return keep("no-branch", "detached HEAD, no branch")
    if ctx.pr_error:
        return keep("gh-error", "gh failed: " + ctx.pr_error)

    branch = wt["branch"]
    prs = list(ctx.by_branch.get(branch, []))
    suffix = re.match(r"^(.+)-\d+$", branch)
    if not prs and suffix:
        # Local name with a -N suffix counts as the PR's branch only if the SHA confirms it.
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

    ok, dirty = dirty_paths(path)
    if not ok:
        return keep("git-error", "git status failed")
    if dirty:
        return keep("uncommitted", f"uncommitted changes, e.g. {dirty[0]} ({len(dirty)} files)")

    oids = [p.get("headRefOid") or "" for p in prs]
    if not all(oids):
        return keep("gh-error", "PR has no head SHA")
    rc, out, err = sh(["git", "-C", path, "rev-list", "--count", wt["head"],
                       "--not", "origin/main", *oids])
    if rc != 0:
        return keep("git-error", "cannot compare with origin/main or the PR head: "
                    + err.strip()[:120])
    unpushed = int(out.strip() or 0)
    if unpushed:
        return keep("unpushed", f"{unpushed} commit(s) not on origin/main or the PR head")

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
    """Return (build dirs to prune, recent). recent means a source file changed after cutoff."""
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
    return targets, recent


def safe_target(rpath, target):
    rt = rp(target)
    return rt != rpath and inside(rt, rpath) and os.path.basename(rt) != ".git"


def remove_worktree(row, ctx, paseo):
    path = row["path"]
    if ctx.root_for(row["rpath"]) is None or row["rpath"] == ctx.main_real:
        return False, "refused: not under a managed root"
    if row["root"] == "paseo" and paseo and ctx.workspaces:
        wsid = ctx.workspaces.get(row["rpath"])
        if wsid:
            rc, _, err = sh([paseo, "workspace", "archive", wsid], timeout=600)
            if rc != 0:
                print(f"  archive {wsid} failed, falling back to git: {err.strip()[:120]}")
    if os.path.exists(path):
        rc, _, err = sh(["git", "-C", ctx.main, "worktree", "remove", "--force", path], timeout=900)
        if rc != 0:
            return False, err.strip()[:200]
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
                    help="never touch this worktree path (repeatable)")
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
    rc, out, err = sh(["git", "-C", main, "worktree", "list", "--porcelain"])
    if rc != 0:
        print(f"git worktree list failed in {main}: {err.strip()}", file=sys.stderr)
        return 2

    say = (lambda *a, **k: None) if args.json else print
    paseo = find_paseo()
    agents = load_agents(paseo)
    workspaces = load_workspaces(paseo)
    prs, pr_error = load_prs(main, args.pr_limit)
    if agents is None:
        say("WARNING: Paseo agent list unavailable; Paseo worktrees are kept.")
    if pr_error:
        say(f"WARNING: gh failed ({pr_error}); every worktree is kept.")

    roots = [("paseo", rp("~/.paseo/worktrees/2qmexue6")),
             ("omp", rp("~/.omp/wt")),
             ("claude", rp(os.path.join(main, ".claude", "worktrees")))]
    ctx = Ctx(main, prs, pr_error, agents, workspaces, roots, args.protect, cwd)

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
        r["size"] = du_bytes(r["rpath"]) if os.path.isdir(r["path"]) else 0
        r["size"] = r["size"] or 0
        r["gradle_targets"], r["gradle_bytes"] = [], 0
        if r["cls"] == "KEEP" and r["why"] not in NEVER_PRUNE and os.path.isdir(r["path"]):
            targets, recent = scan_build_output(r["rpath"], cutoff)
            if targets and not recent:
                r["gradle_targets"] = targets
                r["gradle_bytes"] = sum(du_bytes(t) or 0 for t in targets)

    removable = [r for r in rows if r["cls"] == "REMOVABLE"]
    kept = [r for r in rows if r["cls"] == "KEEP"]
    prune_rows = [r for r in rows if r["gradle_targets"]]
    actions = []

    if args.apply:
        for r in removable:
            ok, msg = remove_worktree(r, ctx, paseo)
            actions.append({"path": r["path"], "action": "remove", "ok": ok, "msg": msg})
            say(f"{'removed' if ok else 'FAILED'}: {r['path']} ({msg})")
        for r in prune_rows:
            for t in r["gradle_targets"]:
                if safe_target(r["rpath"], t) and os.path.exists(t):
                    shutil.rmtree(t, ignore_errors=True)
                    actions.append({"path": t, "action": "gradle-prune", "ok": True, "msg": ""})
        sh(["git", "-C", main, "worktree", "prune"])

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
        print(json.dumps({"worktrees": rows, "summary": summary, "actions": actions}, indent=2))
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
        done = sum(r["size"] for r in removable if any(a["path"] == r["path"] and a["ok"] for a in actions))
        pruned = sum(r["gradle_bytes"] for r in prune_rows)
        print(f"Applied: about {(done + pruned) / GIB:.2f} GiB reclaimed")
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
                               capture_output=True, text=True,
                               env=dict(os.environ, **ident))
            if p.returncode:
                raise RuntimeError(f"git {' '.join(args)} failed: {p.stderr}")
            return p.stdout.strip()

        def write(path, text="x\n"):
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w") as fh:
                fh.write(text)

        g(tmp, "init", "-q", "--bare", origin)
        g(tmp, "init", "-q", "-b", "main", main)
        write(os.path.join(main, "README.md"))
        g(main, "add", ".")
        g(main, "commit", "-q", "-m", "init")
        g(main, "remote", "add", "origin", origin)
        g(main, "push", "-q", "origin", "main")
        base = g(main, "rev-parse", "HEAD")

        # Stubs on PATH: gh returns a JSON file (or fails); paseo ls/workspace ls read files.
        gh_json = os.path.join(tmp, "prs.json")
        agents_json = os.path.join(tmp, "agents.json")
        ws_json = os.path.join(tmp, "ws.json")
        gh_stub = os.path.join(bindir, "gh")
        paseo_stub = os.path.join(bindir, "paseo-stub")
        with open(gh_stub, "w") as fh:
            fh.write('#!/bin/sh\nif [ -n "$FAKE_GH_FAIL" ]; then echo "simulated" >&2; exit 1; fi\n'
                     'cat "$FAKE_GH_JSON"\n')
        with open(paseo_stub, "w") as fh:
            fh.write('#!/bin/sh\ncase "$1 $2" in\n'
                     '  "workspace ls") cat "$FAKE_PASEO_WS" ;;\n'
                     '  "workspace archive") echo "archived $3" ;;\n'
                     '  "ls "*) cat "$FAKE_PASEO_AGENTS" ;;\n'
                     '  *) exit 1 ;;\nesac\n')
        for p in (gh_stub, paseo_stub):
            os.chmod(p, 0o755)

        omp = os.path.join(home, ".omp", "wt")
        paseo_root = os.path.join(home, ".paseo", "worktrees", "2qmexue6")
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
        write(os.path.join(omp, "dirty", "app", "src", "build", "Foo.kt"))
        heads["buildonly"] = add_wt(os.path.join(omp, "buildonly"), "chore/buildonly")
        for rel in ("app/build/out.bin", "local.properties", ".gradle/x.txt"):
            write(os.path.join(omp, "buildonly", rel))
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
        heads["paseo-clean"] = add_wt(os.path.join(paseo_root, "paseo-clean"), "chore/paseo-clean")
        heads["paseo-agent"] = add_wt(os.path.join(paseo_root, "paseo-agent"), "chore/paseo-agent")
        heads["claude-clean"] = add_wt(os.path.join(claude_root, "claude-clean"), "chore/claude-clean")
        heads["outside-wt"] = add_wt(os.path.join(outside, "outside-wt"), "chore/outside")

        # no-pr is the Gradle prune target: old mtimes, build dirs present.
        write(os.path.join(omp, "no-pr", "app", "build", "intermediates", "x.bin"))
        write(os.path.join(omp, "no-pr", ".gradle", "cache.bin"))
        old = time.time() - 3 * 86400
        for dp, dns, fns in os.walk(os.path.join(omp, "no-pr")):
            dns[:] = [d for d in dns if d != ".git"]
            for f in fns:
                if f != ".git":
                    os.utime(os.path.join(dp, f), (old, old))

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
        ]
        with open(gh_json, "w") as fh:
            json.dump(prs, fh)
        with open(agents_json, "w") as fh:
            json.dump([{"cwd": os.path.join(paseo_root, "paseo-agent")}], fh)
        with open(ws_json, "w") as fh:
            json.dump([{"workspaceId": "wks_test", "cwd": os.path.join(paseo_root, "paseo-clean")}], fh)

        env = dict(os.environ, HOME=home, PATH=bindir + os.pathsep + os.environ.get("PATH", ""),
                   PASEO_BIN=paseo_stub, FAKE_GH_JSON=gh_json, FAKE_PASEO_AGENTS=agents_json,
                   FAKE_PASEO_WS=ws_json)
        env.pop("FAKE_GH_FAIL", None)
        me = os.path.abspath(__file__)

        def run_script(args, cwd, extra_env=None):
            e = dict(env, **(extra_env or {}))
            p = subprocess.run([sys.executable, me, *args], cwd=cwd, env=e,
                               capture_output=True, text=True)
            return p

        def by_name(rows):
            out = {}
            for r in rows:
                out[os.path.basename(r["path"])] = r
            return out

        # 1. Dry run classification.
        p = run_script(["--json", "--main", main, "--protect", os.path.join(omp, "protected")], main)
        check(p.returncode == 0, f"dry run exit {p.returncode}: {p.stderr[-300:]}")
        data = json.loads(p.stdout) if p.returncode == 0 else {"worktrees": [], "summary": {}}
        rows = by_name(data["worktrees"])
        expect = {
            "merged-clean": ("REMOVABLE", "done-pr"),
            "open-pr": ("KEEP", "open-pr"),
            "no-pr": ("KEEP", "no-pr"),
            "dirty": ("KEEP", "uncommitted"),
            "buildonly": ("REMOVABLE", "done-pr"),
            "unpushed": ("KEEP", "unpushed"),
            "empty": ("KEEP", "no-pr"),
            "suffix-ok": ("REMOVABLE", "done-pr"),
            "suffix-bad": ("KEEP", "no-pr"),
            "space name": ("REMOVABLE", "done-pr"),
            "protected": ("KEEP", "protected"),
            "paseo-clean": ("REMOVABLE", "done-pr"),
            "paseo-agent": ("KEEP", "agent"),
            "claude-clean": ("REMOVABLE", "done-pr"),
            "outside-wt": ("KEEP", "outside"),
            os.path.basename(main): ("KEEP", "main"),
        }
        for name, (cls, why) in expect.items():
            r = rows.get(name)
            check(r is not None and r["cls"] == cls and r["why"] == why,
                  f"{name}: expected {cls}/{why}, got {r and (r['cls'], r['why'], r['reason'])}")
        check(rows.get("suffix-ok", {}).get("reason", "").find("-N suffix") >= 0,
              "suffix-ok reason should mention the -N suffix confirmation")
        check(rows.get("no-pr", {}).get("gradle_bytes", 0) > 0,
              "no-pr should report prunable build output")
        check(rows.get("open-pr", {}).get("gradle_bytes", 0) == 0,
              "open-pr was modified recently: its build output must not be pruned")
        check(rows.get("paseo-agent", {}).get("gradle_bytes", 0) == 0,
              "an agent-owned worktree must not be pruned")
        check(data["summary"].get("mode") == "dry-run", "summary should say dry-run")
        check(os.path.isdir(os.path.join(omp, "merged-clean")), "dry run deleted a worktree")

        # 2. Running from a worktree keeps it.
        p = run_script(["--json", "--main", main], os.path.join(omp, "merged-clean"))
        rows2 = by_name(json.loads(p.stdout)["worktrees"]) if p.returncode == 0 else {}
        check(rows2.get("merged-clean", {}).get("why") == "self",
              "worktree the script runs from must be kept (self)")

        # 3. gh failure keeps everything.
        p = run_script(["--json", "--main", main], main, {"FAKE_GH_FAIL": "1"})
        rows3 = json.loads(p.stdout)["worktrees"] if p.returncode == 0 else []
        check(rows3 and not any(r["cls"] == "REMOVABLE" for r in rows3),
              "gh failure must keep every worktree")

        # 4. Apply: removes REMOVABLE only, prunes stale build output only.
        p = run_script(["--apply", "--main", main, "--protect", os.path.join(omp, "protected")], main)
        check(p.returncode == 0, f"apply exit {p.returncode}: {p.stderr[-300:]}")
        for name in ("merged-clean", "buildonly", "suffix-ok", "space name", "paseo-clean", "claude-clean"):
            path = {"paseo-clean": os.path.join(paseo_root, name), "claude-clean": os.path.join(claude_root, name)}.get(
                name, os.path.join(omp, name))
            check(not os.path.exists(path), f"apply should remove {name}")
        for name in ("open-pr", "dirty", "unpushed", "no-pr", "protected"):
            check(os.path.isdir(os.path.join(omp, name)), f"apply must keep {name}")
        check(os.path.isdir(os.path.join(paseo_root, "paseo-agent")), "apply must keep paseo-agent")
        check(os.path.isdir(os.path.join(outside, "outside-wt")), "apply must keep outside-wt")
        check(not os.path.exists(os.path.join(omp, "no-pr", "app", "build")), "no-pr app/build should be pruned")
        check(not os.path.exists(os.path.join(omp, "no-pr", ".gradle")), "no-pr .gradle should be pruned")
        check(os.path.exists(os.path.join(omp, "no-pr", ".git")), "no-pr must keep its git link")
        check(os.path.isfile(os.path.join(omp, "dirty", "app", "src", "build", "Foo.kt")),
              "uncommitted source under src/build must survive")
        listing = g(main, "worktree", "list", "--porcelain")
        check(os.path.join(omp, "merged-clean") not in listing, "git registration of removed worktree remains")
    finally:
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
