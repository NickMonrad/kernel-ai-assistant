#!/usr/bin/env python3
"""Export the `:core:skills` router-test `route()` calls and the results they assert (#2647).

The golden phrase table (`core/skills/src/sharedTest/resources/router/golden.jsonl`) is seeded from the router unit
tests: every `route()` call the tests make, with the intent and slots the test asserts for it. This script is the
repeatable form of the 13 Dec one-off export. It parses the Kotlin test sources statically — no router is run — so a
seeded row asserts exactly what its source test asserted, and nothing more.

What it extracts, per `route()` call:
  - the phrase (a string literal at the call site, or the parameter value resolved from @ValueSource / @CsvSource /
    @MethodSource);
  - the asserted result: an intent (RegexMatch), a NeedsSlot (intent + missing slot), a FallThrough, a forbidden
    intent, or a frame verdict — only the fields the test actually asserts;
  - the router configuration the test used, when it pins one (a fixed clock);
  - the test class, for the row's `source`.

It is conservative: a call whose asserted result cannot be read with confidence is skipped and counted, never guessed.
Run it, then feed its JSON to `scripts/import_router_test_phrases.py`, which merges the rows into the table.

    python3 scripts/export_router_test_phrases.py            # writes build/router-test-export.json
    python3 scripts/export_router_test_phrases.py --json     # also prints the records
"""

import argparse
import bisect
import fnmatch
import json
import os
import re
import sys

TEST_ROOT = os.path.join("core", "skills", "src", "test", "java", "com", "kernel", "ai", "core", "skills")

# Files in the test root that exercise QuickIntentRouter.route(). Everything else is ignored.
ROUTER_TEST_GLOBS = (
    "QuickIntentRouter*.kt",
    "RouterFramesTest.kt",
    "RouterLeadsTest.kt",
    "NzHolidayRoutingTest.kt",
    "FramedTurnGateTest.kt",
    "ReminderBareHourTest.kt",
    "ReminderLeadingZeroTimeTest.kt",
    "SpokenClockTest.kt",
    "WeatherOnPlaceRoutingTest.kt",
    "CalendarAmPmSlotTest.kt",
    "CalendarBareHourTest.kt",
    "PlaceMissOfferShapeTest.kt",
    "SaveMemoryListGuardTest.kt",
)


# ── comment stripping ─────────────────────────────────────────────────────────────────────────────────────────────


def strip_comments(src):
    # Remove // and /* */ comments, leaving string literals (and their contents) untouched.
    # Returns text with newlines preserved so line numbers survive. Kotlin string forms handled:
    # double-quoted, escaped quotes, triple-quoted raw strings, and char literals.
    out = []
    i = 0
    n = len(src)
    line = []
    while i < n:
        c = src[i]
        if c == '"':
            if src.startswith('"""', i):
                j = src.find('"""', i + 3)
                j = n if j == -1 else j + 3
                line.append(src[i:j])
                i = j
                continue
            j = i + 1
            buf = ['"']
            while j < n:
                d = src[j]
                buf.append(d)
                if d == '\\':
                    if j + 1 < n:
                        buf.append(src[j + 1])
                        j += 2
                        continue
                    j += 1
                    break
                if d == '"':
                    j += 1
                    break
                j += 1
            line.append(''.join(buf))
            i = j
            continue
        if c == "'":
            j = i + 1
            buf = ["'"]
            while j < n:
                d = src[j]
                buf.append(d)
                if d == '\\':
                    if j + 1 < n:
                        buf.append(src[j + 1])
                        j += 2
                        continue
                    j += 1
                    break
                if d == "'":
                    j += 1
                    break
                j += 1
            line.append(''.join(buf))
            i = j
            continue
        if c == '/' and i + 1 < n and src[i + 1] == '/':
            j = src.find('\n', i)
            i = n if j == -1 else j
            continue
        if c == '/' and i + 1 < n and src[i + 1] == '*':
            j = src.find('*/', i + 2)
            j = n if j == -1 else j + 2
            seg = src[i:j]
            line.append('\n' * seg.count('\n'))
            i = j
            continue
        line.append(c)
        i += 1
    return ''.join(line).split('\n')


# ── bracket matching ──────────────────────────────────────────────────────────────────────────────────────────────


def match_bracket(src, start, open_ch, close_ch):
    """Index of the close_ch matching the open_ch at src[start], or -1. String-aware."""
    depth = 0
    i = start
    n = len(src)
    while i < n:
        c = src[i]
        if c == '"':
            if src.startswith('"""', i):
                j = src.find('"""', i + 3)
                i = n if j == -1 else j + 3
                continue
            i += 1
            while i < n and src[i] != '"':
                i += 2 if src[i] == '\\' else 1
            i += 1
            continue
        if c == "'":
            i += 1
            while i < n and src[i] != "'":
                i += 2 if src[i] == '\\' else 1
            i += 1
            continue
        if c == open_ch:
            depth += 1
        elif c == close_ch:
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return -1


def find_balanced(src, start, open_ch='{', close_ch='}'):
    return match_bracket(src, start, open_ch, close_ch)


# ── string literals ───────────────────────────────────────────────────────────────────────────────────────────────


def parse_kotlin_string(lit):
    """Decode a Kotlin string literal (including the quotes) to its value, or None if not a plain literal."""
    if lit is None:
        return None
    if lit.startswith('"""'):
        if lit.endswith('"""') and len(lit) >= 6:
            return lit[3:-3]
        return None
    if len(lit) >= 2 and lit.startswith('"') and lit.endswith('"'):
        body = lit[1:-1]
        out = []
        i = 0
        while i < len(body):
            c = body[i]
            if c == '\\' and i + 1 < len(body):
                d = body[i + 1]
                mapping = {'n': '\n', 't': '\t', 'r': '\r', '"': '"', "'": "'", '\\': '\\', '$': '$'}
                out.append(mapping.get(d, d))
                i += 2
                continue
            out.append(c)
            i += 1
        return ''.join(out)
    return None


def scan_string_literals(src):
    """Yield (start_index, literal_text) for every string literal in src, in order."""
    res = []
    i = 0
    n = len(src)
    while i < n:
        c = src[i]
        if c == '"':
            if src.startswith('"""', i):
                j = src.find('"""', i + 3)
                j = n if j == -1 else j + 3
                res.append((i, src[i:j]))
                i = j
                continue
            j = i + 1
            while j < n:
                if src[j] == '\\':
                    j += 2
                    continue
                if src[j] == '"':
                    j += 1
                    break
                j += 1
            res.append((i, src[i:j]))
            i = j
            continue
        if c == "'":
            j = i + 1
            while j < n:
                if src[j] == '\\':
                    j += 2
                    continue
                if src[j] == "'":
                    j += 1
                    break
                j += 1
            i = j
            continue
        i += 1
    return res


# ── test method extraction ────────────────────────────────────────────────────────────────────────────────────────

TEST_ANN = re.compile(r'@(Test|ParameterizedTest)\b')
FUN_RE = re.compile(r'\bfun\s+(?:`([^`]+)`|([A-Za-z_][A-Za-z0-9_]*))\s*\(')


def extract_test_methods(src):
    """Return a list of dicts for each @Test/@ParameterizedTest fun: name, params, body, expr_body."""
    methods = []
    for m in TEST_ANN.finditer(src):
        fun_m = FUN_RE.search(src, m.end())
        if not fun_m:
            continue
        between = src[m.end():fun_m.start()]
        if re.search(r'\bfun\b', between):
            continue
        name = fun_m.group(1) or fun_m.group(2)
        paren_open = fun_m.end() - 1
        paren_close = match_bracket(src, paren_open, '(', ')')
        if paren_close == -1:
            continue
        params = src[paren_open + 1:paren_close]
        after = src[paren_close + 1:paren_close + 400]
        brace = after.find('{')
        eq = after.find('=')
        if eq != -1 and (brace == -1 or eq < brace):
            eol = after.find('\n')
            body = after if eol == -1 else after[:eol]
            methods.append({'name': name, 'ann_start': m.start(), 'params': params,
                            'body': body, 'expr_body': True})
            continue
        if brace == -1:
            continue
        body_open = paren_close + 1 + brace
        body_close = find_balanced(src, body_open)
        if body_close == -1:
            continue
        body = src[body_open + 1:body_close]
        methods.append({'name': name, 'ann_start': m.start(), 'params': params,
                        'body': body, 'expr_body': False})
    return methods


# ── annotation / phrase-source resolution ─────────────────────────────────────────────────────────────────────────


def find_annotation(src, method, ann_name):
    """Return the argument text of @ann_name(...) in this method's own annotation block, or None.

    The block runs from the method's @Test/@ParameterizedTest annotation (ann_start) to its `fun`. Searching only
    there stops a method with no @CsvSource from inheriting the previous method's.
    """
    fun_pos = src.find('fun', method['ann_start'])
    idx = src.rfind('@' + ann_name, method['ann_start'], fun_pos)
    if idx == -1:
        return None
    paren = src.find('(', idx)
    if paren == -1:
        return ''
    close = match_bracket(src, paren, '(', ')')
    if close == -1:
        return None
    return src[paren + 1:close]


def parse_value_source(arg_text):
    m = re.search(r'strings\s*=\s*\[(.*?)\]', arg_text, re.DOTALL)
    if not m:
        return []
    out = []
    for _, lit in scan_string_literals(m.group(1)):
        val = parse_kotlin_string(lit)
        if val is not None:
            out.append(val)
    return out


def parse_csv_source(arg_text):
    delim = ','
    dm = re.search(r"delimiter\s*=\s*'(.)'", arg_text)
    if dm:
        delim = dm.group(1)
    vm = re.search(r'value\s*=\s*\[(.*)\]', arg_text, re.DOTALL)
    inner = vm.group(1) if vm else re.sub(r"^\s*delimiter\s*=\s*'[^']*'\s*,?", '', arg_text)
    lits = [(s, parse_kotlin_string(l)) for s, l in scan_string_literals(inner)]
    lits = [(s, v) for s, v in lits if v is not None]
    rows = []
    i = 0
    while i < len(lits):
        v = lits[i][1]
        if delim in v:
            rows.append(v.split(delim))
            i += 1
        else:
            cols = [v]
            j = i + 1
            while j < len(lits) and delim not in lits[j][1]:
                cols.append(lits[j][1])
                j += 1
            rows.append(cols)
            i = j
    return rows


def parse_method_source_rows(src, method):
    """@MethodSource("name") -> list of argument lists (one per Arguments.of)."""
    arg_text = find_annotation(src, method, 'MethodSource')
    if arg_text is None:
        return []
    ids = re.findall(r'[A-Za-z_][A-Za-z0-9_]*', arg_text)
    if not ids:
        return []
    func_name = ids[-1]
    fm = re.search(r'\bfun\s+' + re.escape(func_name) + r'\s*\(', src)
    if not fm:
        return []
    paren = fm.end() - 1
    close = match_bracket(src, paren, '(', ')')
    if close == -1:
        return []
    after = src[close + 1:]
    eq = after.find('=')
    brace = after.find('{')
    if eq != -1 and (brace == -1 or eq < brace):
        # Expression body, e.g. `= Stream.of(Arguments.of(...), …)` or `= listOf(route(...), …)`. The expression can
        # span many lines, so take the whole call by matching the first '(' rather than stopping at the line end.
        expr = after[eq + 1:]
        po = expr.find('(')
        if po == -1:
            return []
        pc = match_bracket(expr, po, '(', ')')
        body = expr[:pc + 1] if pc != -1 else expr
    else:
        if brace == -1:
            return []
        bo = close + 1 + brace
        bc = find_balanced(src, bo)
        if bc == -1:
            return []
        body = src[bo + 1:bc]
    rows = []
    for am in re.finditer(r'Arguments\.of\s*\(', body):
        po = am.end() - 1
        pc = match_bracket(body, po, '(', ')')
        if pc == -1:
            continue
        args_src = body[po + 1:pc]
        cells = [parse_kotlin_string(l) for _, l in scan_string_literals(args_src)]
        cells = [c for c in cells if c is not None]
        if cells:
            rows.append(cells)
    return rows


# ── assertion reading ─────────────────────────────────────────────────────────────────────────────────────────────


def find_calls(body, name):
    out = []
    for m in re.finditer(r'\b' + re.escape(name) + r'\s*\(', body):
        po = m.end() - 1
        pc = match_bracket(body, po, '(', ')')
        if pc != -1:
            out.append(body[po + 1:pc])
    return out


def split_top_args(args_src):
    args = []
    depth = 0
    cur = []
    i = 0
    n = len(args_src)
    while i < n:
        c = args_src[i]
        if c == '"':
            cur.append(c)
            i += 1
            while i < n:
                cur.append(args_src[i])
                if args_src[i] == '\\':
                    i += 1
                    if i < n:
                        cur.append(args_src[i])
                    i += 1
                    continue
                if args_src[i] == '"':
                    i += 1
                    break
                i += 1
            continue
        if c in '([{':
            depth += 1
        elif c in ')]}':
            depth -= 1
        if c == ',' and depth == 0:
            args.append(''.join(cur))
            cur = []
            i += 1
            continue
        cur.append(c)
        i += 1
    if cur:
        args.append(''.join(cur))
    return [a.strip() for a in args]


def is_template(value):
    """True when a decoded string contains a Kotlin `$name` / `${...}` interpolation (not a plain literal)."""
    return re.search(r'\$(?:[a-zA-Z_{])', value) is not None


def parse_literal(arg):
    """Return the value of arg if it is exactly one plain string literal, else None.

    A `$name` interpolation makes the value parameterised, not a literal, so it returns None.
    """
    arg = arg.strip()
    lits = scan_string_literals(arg)
    if len(lits) == 1:
        start, lit = lits[0]
        if start == 0 and len(lit) == len(arg):
            val = parse_kotlin_string(lit)
            if val is not None and not is_template(val):
                return val
    return None


def classify_actual(expr):
    if re.search(r'\bintentName\b', expr):
        return ('intent', None)
    if re.search(r'\b(?:intentOf|routedIntent|routedIntentName)\s*\(', expr):
        return ('intent', None)
    m = re.search(r'\.get\(\s*"([a-z_][a-z0-9_]*)"\s*\)', expr)
    if m:
        return ('slot', m.group(1))
    m = re.search(r'\.params\s*\[\s*"([a-z_][a-z0-9_]*)"\s*\]', expr)
    if m:
        return ('slot', m.group(1))
    m = re.search(r'\.params\s*\.\s*get\(\s*"([a-z_][a-z0-9_]*)"\s*\)', expr)
    if m:
        return ('slot', m.group(1))
    if re.search(r'\bmissingSlot\b', expr):
        return ('missing', None)
    return ('other', None)


class RawExpectation:
    def __init__(self):
        self.intent = None
        self.intent_is_param = False
        self.slots = {}
        self.slot_params = {}
        self.missing = None
        self.missing_is_param = False
        self.forbidden = []
        self.frame = None
        self.kinds = set()
        # True when the intent is read through a helper or a `when` that also accepts NeedsSlot: the source passes for
        # RegexMatch or NeedsSlot, so the row is `intent_or_slot`, not `intent`.
        self.lenient = False


def lenient_helper_names(src):
    """Names of the file's functions whose body routes both RegexMatch and NeedsSlot (e.g. intentOf, routeToNote)."""
    out = set()
    for m in re.finditer(r'\bfun\s+(?:`[^`]+`|([A-Za-z_][A-Za-z0-9_]*))\s*\(', src):
        name = m.group(1)
        if not name:
            continue
        rest = src[m.end():m.end() + 1500]
        cut = re.search(r'\n\s*(?:private\s+|internal\s+|override\s+)?(?:fun\s|@)', rest)
        text = rest[:cut.start()] if cut else rest
        if 'RegexMatch' in text and 'NeedsSlot' in text:
            out.add(name)
    return out


def blank_lenient_whens(body):
    """Blank (same length) every `when` block that has both a RegexMatch and a NeedsSlot branch.

    Returns (text, names): the text, and the names bound to such a block (`val x = when (...) {...}`).
    """
    out = body
    names = set()
    for m in re.finditer(r'\bwhen\s*\(', body):
        bo = body.find('{', m.end())
        if bo == -1:
            continue
        bc = find_balanced(body, bo)
        if bc == -1:
            continue
        block = body[bo:bc + 1]
        if 'RegexMatch' in block and 'NeedsSlot' in block:
            out = out[:bo] + ' ' * (bc + 1 - bo) + out[bc + 1:]
            bind = re.search(r'\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*$', body[:m.start()])
            if bind:
                names.add(bind.group(1))
    return out, names


CAST_RE = re.compile(r'\b(?:is|as\??)\s+(?:[A-Za-z_]\w*\.)*(NeedsSlot|RegexMatch|FallThrough|ClassifierMatch)\b')
EITHER_RE = re.compile(r'RegexMatch\b[^;\n]*\|\|[^;\n]*NeedsSlot\b|NeedsSlot\b[^;\n]*\|\|[^;\n]*RegexMatch\b')


def blank_calls(body, name):
    """Blank (same length) every call to `name(...)`. Used for assertFalse: it asserts the opposite of its argument."""
    out = body
    for m in re.finditer(r'\b' + re.escape(name) + r'\s*\(', body):
        po = m.end() - 1
        pc = match_bracket(body, po, '(', ')')
        if pc != -1:
            out = out[:m.start()] + ' ' * (pc + 1 - m.start()) + out[pc + 1:]
    return out


def read_body_assertions(body, lenient_helpers=frozenset()):
    r = RawExpectation()
    # `when` blocks that accept both results are read as lenient, so their NeedsSlot branch is not a strict kind.
    body, lenient_vars = blank_lenient_whens(body)
    if EITHER_RE.search(blank_calls(body, 'assertFalse')):
        r.lenient = True

    for args in find_calls(body, 'assertInstanceOf'):
        a = split_top_args(args)
        if not a:
            continue
        cls = a[0]
        if 'NeedsSlot' in cls:
            r.kinds.add('needs_slot')
        elif 'RegexMatch' in cls:
            r.kinds.add('regex')
        elif 'FallThrough' in cls:
            r.kinds.add('fallthrough')
        elif 'ClassifierMatch' in cls:
            r.kinds.add('classifier')

    if find_calls(body, 'assertFallThrough'):
        r.kinds.add('fallthrough')

    # `assertTrue(x is NeedsSlot)`, `assertTrue(x is RegexMatch && ...)` and casts `x as NeedsSlot` (#2647 M2).
    for m in CAST_RE.finditer(blank_calls(body, 'assertFalse')):
        r.kinds.add({'NeedsSlot': 'needs_slot', 'RegexMatch': 'regex', 'FallThrough': 'fallthrough',
                     'ClassifierMatch': 'classifier'}[m.group(1)])

    for args in find_calls(body, 'assertRegexMatch'):
        a = split_top_args(args)
        # Two signatures exist: assertRegexMatch(result, "intent", input) and assertRegexMatch("intent", result).
        # The intent is whichever of the first two args is a plain snake_case string literal.
        for cand in (a[1] if len(a) >= 2 else None, a[0] if a else None):
            if cand is None:
                continue
            v = parse_literal(cand)
            if v is not None and re.fullmatch(r'[a-z_][a-z0-9_]*', v):
                r.intent = v
                break
        r.kinds.add('regex')

    for fname in ('assertRegex', 'assertRegexIntentIs'):
        for args in find_calls(body, fname):
            a = split_top_args(args)
            for cand in a[:2]:
                v = parse_literal(cand)
                if v and re.fullmatch(r'[a-z_][a-z0-9_]*', v):
                    r.intent = v
            r.kinds.add('regex')

    for args in find_calls(body, 'assertEquals'):
        a = split_top_args(args)
        if len(a) < 2:
            continue
        expected_src, actual_src = a[0], a[1]
        kind, key = classify_actual(actual_src)
        lit = parse_literal(expected_src)
        if kind == 'intent':
            if lit is not None:
                r.intent = lit
            else:
                r.intent = expected_src.strip()
                r.intent_is_param = True
            if (lenient_helpers and re.search(r'\b(?:' + '|'.join(map(re.escape, lenient_helpers)) + r')\s*\(', actual_src)) \
                    or any(re.search(r'\b' + re.escape(v) + r'\b', actual_src) for v in lenient_vars):
                r.lenient = True
        elif kind == 'slot' and lit is not None:
            r.slots[key] = lit
        elif kind == 'slot':
            r.slot_params[key] = expected_src.strip()
        elif kind == 'missing':
            if lit is not None:
                r.missing = lit
            else:
                r.missing = expected_src.strip()
                r.missing_is_param = True
        if expected_src.strip() == 'null' and re.search(r'\b(?:intentOf|routedIntent)\s*\(', actual_src):
            r.kinds.add('fallthrough')

    for args in find_calls(body, 'assertNotEquals'):
        a = split_top_args(args)
        if len(a) >= 2:
            v = parse_literal(a[0])
            if v and re.search(r'\b(?:intentOf|routedIntent)\s*\(', a[1]):
                r.forbidden.append(v)

    for args in find_calls(body, 'assertFrame'):
        a = split_top_args(args)
        if len(a) >= 2:
            v = parse_literal(a[1])
            if v:
                r.frame = v
        r.kinds.add('fallthrough')

    return r


class Expectation:
    def __init__(self):
        self.route = None
        self.intent = None
        self.slots = {}
        self.missing = None
        self.forbidden = []
        self.frame = None
        self.confident = False

    def to_dict(self):
        d = {'route': self.route}
        if self.intent is not None:
            d['intent'] = self.intent
        if self.slots:
            d['slots'] = dict(self.slots)
        if self.missing is not None:
            d['missing'] = self.missing
        if self.forbidden:
            d['forbidden'] = list(self.forbidden)
        if self.frame is not None:
            d['frame'] = self.frame
        return d


def build_expectation(r):
    e = Expectation()
    kinds = r.kinds
    if r.lenient and r.intent is not None and not r.intent_is_param and r.missing is None:
        # The source passes for RegexMatch or NeedsSlot (#2647 M1): the router may route the intent either way.
        e.route = 'intent_or_slot'
        e.intent = r.intent
        e.slots = dict(r.slots)
        e.confident = True
        return e
    if 'needs_slot' in kinds:
        e.route = 'slot'
        e.intent = r.intent
        e.missing = r.missing
        e.slots = dict(r.slots)
        e.confident = r.intent is not None and not r.intent_is_param
    elif r.intent is not None and not r.intent_is_param:
        e.route = 'intent'
        e.intent = r.intent
        e.slots = dict(r.slots)
        e.confident = True
    elif r.forbidden:
        e.route = 'not'
        e.forbidden = list(r.forbidden)
        e.confident = True
    elif 'fallthrough' in kinds and 'regex' not in kinds and 'needs_slot' not in kinds:
        e.route = 'fallthrough'
        e.frame = r.frame
        e.confident = True
    return e


# ── config detection ──────────────────────────────────────────────────────────────────────────────────────────────


def _iso(y, mo, d, h, mi):
    return f"{int(y):04d}-{int(mo):02d}-{int(d):02d}T{int(h):02d}:{int(mi):02d}:00"


def detect_pinned_day(file_src):
    """(year, month, day) from a `LocalDate.of(...)` the file pins, or None."""
    m = re.search(r'LocalDate\.of\(\s*(\d{4})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*\)', file_src)
    if m:
        return tuple(int(g) for g in m.groups())
    return None


def detect_file_level_clock(file_src):
    """The clock of the file's single `QuickIntentRouter(clock = { ... })`, or None.

    Only returned when the file pins exactly one clock, so a file with several routers is left to per-method detection.
    """
    clocks = set()
    for m in re.finditer(r'QuickIntentRouter\(\s*clock\s*=\s*\{([^}]*)\}', file_src):
        inner = m.group(1)
        c = re.search(r'LocalDateTime\.of\(\s*(\d{4})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})',
                      inner)
        if c:
            clocks.add(_iso(*c.groups()))
            continue
        c = re.search(r'LocalDate\.of\(\s*(\d{4})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*\)\.atTime\(\s*(\d{1,2})\s*,\s*(\d{1,2})',
                      inner)
        if c:
            clocks.add(_iso(*c.groups()))
    if len(clocks) == 1:
        return clocks.pop()
    return None


def detect_clock(body, file_src):
    """The clock a test method pins, or None for the router default.

    Order: a clock literal in the method body; a `routerAt(hour[, minute])` / `routerAt("HH:MM")` call combined with
    the day the file pins; otherwise the file's single router clock.
    """
    m = re.search(r'LocalDateTime\.of\(\s*(\d{4})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})',
                  body)
    if m:
        return _iso(*m.groups())
    m = re.search(r'LocalDate\.of\(\s*(\d{4})\s*,\s*(\d{1,2})\s*,\s*(\d{1,2})\s*\)\.atTime\(\s*(\d{1,2})\s*,\s*(\d{1,2})',
                  body)
    if m:
        return _iso(*m.groups())
    day = detect_pinned_day(file_src)
    if day is not None:
        y, mo, d = day
        m = re.search(r'\brouterAt\(\s*(\d{1,2})\s*(?:,\s*(\d{1,2}))?\s*\)', body)
        if m:
            return _iso(y, mo, d, m.group(1), m.group(2) or 0)
        m = re.search(r'\brouterAt\(\s*"(\d{1,2}):(\d{2})"\s*\)', body)
        if m:
            return _iso(y, mo, d, m.group(1), m.group(2))
    return detect_file_level_clock(file_src)


# ── phrase detection ──────────────────────────────────────────────────────────────────────────────────────────────


def route_call_phrases(body):
    """Direct `.route("literal")` calls in a body -> list of (phrase, position), in source order."""
    out = []
    for rm in re.finditer(r'\.route\(\s*', body):
        po = rm.end() - 1
        close = match_bracket(body, po, '(', ')')
        if close == -1:
            continue
        arg = body[po + 1:close]
        for _, lit in scan_string_literals(arg):
            val = parse_kotlin_string(lit)
            if val is not None and not is_template(val):
                out.append((val, rm.start()))
                break
    return out


HELPER_PHRASE_FUNCS = {
    # helper name -> route kind it asserts internally (None = unknown, read from the body)
    'route': 'regex',
    'askedSlot': 'needs_slot',
    'routedIntent': None,
    'routedIntentName': None,
}


def _helper_body(src, pc):
    """The body of a function whose parameter list closed at src[pc]: expression (`= …`) or block (`{ … }`)."""
    after = src[pc + 1:]
    eq = after.find('=')
    brace = after.find('{')
    candidates = [(kind, pos) for kind, pos in (('=', eq), ('{', brace)) if pos != -1]
    if not candidates:
        return None
    kind, pos = min(candidates, key=lambda x: x[1])
    if kind == '=':
        eol = after.find('\n', pos)
        return after[pos + 1:eol] if eol != -1 else after[pos + 1:]
    bc = find_balanced(after, pos)
    return after[pos + 1:bc] if bc != -1 else None


def parse_helper_phrase_params(src):
    """For each route-wrapping helper defined in the file, the index of the parameter it routes.

    The helper passes one of its parameters to `.route(...)`; that parameter is the phrase. `route(input,
    classifierIntent, …)` routes index 0, `route(router, text)` routes index 1. Returns {helper: index}.
    """
    result = {}
    for fname in HELPER_PHRASE_FUNCS:
        for m in re.finditer(r'\bfun\s+' + re.escape(fname) + r'\s*\(', src):
            po = m.end() - 1
            pc = match_bracket(src, po, '(', ')')
            if pc == -1:
                continue
            pnames = []
            for p in split_top_args(src[po + 1:pc]):
                pm = re.match(r'\s*([A-Za-z_][A-Za-z0-9_]*)\s*:', p)
                pnames.append(pm.group(1) if pm else None)
            body = _helper_body(src, pc)
            if not body:
                continue
            rm = re.search(r'\.route\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*\)', body)
            if rm and rm.group(1) in pnames:
                result[fname] = pnames.index(rm.group(1))
                break
    return result


def helper_call_phrases(body, helper_params):
    """Calls to file-local helpers that wrap route() with a literal phrase -> list of (phrase, kind_hint).

    The phrase is the argument at the position the helper's own definition routes (see parse_helper_phrase_params);
    a call whose phrase argument is not a literal (a `forEach { route(it, …) }` loop variable) is skipped. Method
    calls (`router.route(…`) are skipped; those are direct route() calls handled elsewhere.
    """
    out = []
    for fname, kind in HELPER_PHRASE_FUNCS.items():
        idx = helper_params.get(fname)
        if idx is None:
            continue
        for m in re.finditer(r'\b' + re.escape(fname) + r'\s*\(', body):
            if m.start() > 0 and body[m.start() - 1] == '.':
                continue
            po = m.end() - 1
            pc = match_bracket(body, po, '(', ')')
            if pc == -1:
                continue
            args = split_top_args(body[po + 1:pc])
            if idx < len(args):
                v = parse_literal(args[idx])
                if v is not None:
                    out.append((v, kind))
    return out


def _loop_var_routed(block, loop_var, helper_params):
    """True when the forEach loop variable is the text a route() call routes inside the block.

    Distinguishes `listOf(phrases).forEach { route(it, …) }` (the list is the phrases) from
    `listOf(classifierAnswers).forEach { answer -> routedIntent(router, input) }` (the list is not the phrases).
    """
    if re.search(r'\.route\(\s*' + re.escape(loop_var) + r'\s*[,)]', block):
        return True
    for fname in HELPER_PHRASE_FUNCS:
        for m in re.finditer(r'\b' + re.escape(fname) + r'\s*\(', block):
            if m.start() > 0 and block[m.start() - 1] == '.':
                continue
            po = m.end() - 1
            pc = match_bracket(block, po, '(', ')')
            if pc == -1:
                continue
            args = [a.strip() for a in split_top_args(block[po + 1:pc])]
            idx = helper_params.get(fname)
            if idx is not None:
                if idx < len(args) and args[idx] == loop_var:
                    return True
            elif any(a == loop_var for a in args):
                return True
    return False


def extract_foreach_blocks(body, helper_params):
    """`listOf("p1", …).forEach { … }` blocks -> list of (phrases, block_body).

    The loop variable is not a literal, so these phrases come from the list and the expectation from the block. Only
    blocks that route the loop variable qualify; a list of classifier answers routed past the loop variable does not.
    """
    out = []
    for m in re.finditer(r'\blistOf\s*\(', body):
        po = m.end() - 1
        pc = match_bracket(body, po, '(', ')')
        if pc == -1:
            continue
        rest = body[pc + 1:pc + 40].lstrip()
        if not rest.startswith('.forEach'):
            continue
        phrases = [parse_kotlin_string(l) for _, l in scan_string_literals(body[po + 1:pc])]
        phrases = [p for p in phrases if p is not None and not is_template(p)]
        if not phrases:
            continue
        fb = body.find('{', pc)
        if fb == -1:
            continue
        fbc = find_balanced(body, fb)
        if fbc == -1:
            continue
        block = body[fb + 1:fbc]
        lm = re.match(r'\s*([A-Za-z_][A-Za-z0-9_]*)\s*->', block[:60])
        loop_var = lm.group(1) if lm else 'it'
        if not _loop_var_routed(block, loop_var, helper_params):
            continue
        out.append((phrases, block))
    return out


def param_names(params):
    names = []
    for pm in re.finditer(r'([A-Za-z_][A-Za-z0-9_]*)\s*:\s*[A-Za-z]', params):
        names.append(pm.group(1))
    return names


def param_is_routed(body, param):
    """True when the phrase parameter is passed to route() or a route-wrapping helper.

    A @ValueSource whose strings are map keys (RouterFramesTest HIGH_SAMPLES) fails this: the body routes a value
    looked up from the key, never the key itself, so the keys are not phrases.
    """
    if re.search(r'\.route\(\s*' + re.escape(param) + r'\b', body):
        return True
    for fname in HELPER_PHRASE_FUNCS:
        for args in find_calls(body, fname):
            for cand in split_top_args(args):
                if re.search(r'\b' + re.escape(param) + r'\b', cand):
                    return True
    return False


# ── per-file extraction ───────────────────────────────────────────────────────────────────────────────────────────


BIND_PREFIX_RE = re.compile(r'\b(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*[\w.]*$')
IDENT_RE = re.compile(r'[A-Za-z_][A-Za-z0-9_]*')


def bound_result_var(body, pos):
    """The variable a route() call's result is assigned to (`val x = morning.route(...)`), or None."""
    line_start = body.rfind('\n', 0, pos) + 1
    m = BIND_PREFIX_RE.search(body[line_start:pos])
    return m.group(1) if m else None


def derived_names(body, var):
    """Names that hold a value derived from route result `var`: `val n = var as NeedsSlot`, `val n = (var as X)`."""
    pat = r'\b(?:val|var)\s+([A-Za-z_]\w*)\s*(?::[^=\n]+)?=\s*\(?\s*' + re.escape(var) + r'\b'
    return set(re.findall(pat, body))


def attributed_segments(work, direct_calls):
    """For a method with several route() calls: (phrase, assertion text) per call, each call owning its assertions.

    Each call's segment runs from its own line to the next call's line. Within it, a line that names the variable
    holding a call's result (or a value derived from it) belongs to that call only: a line naming another call's
    result is left out (#2647 M2). A line that names no result variable is kept, as before.
    """
    lines = work.split('\n')
    starts = []
    off = 0
    for line in lines:
        starts.append(off)
        off += len(line) + 1
    call_line = [bisect.bisect_right(starts, pos) - 1 for _ph, pos in direct_calls]
    owned_by = []
    for _ph, pos in direct_calls:
        var = bound_result_var(work, pos)
        owned_by.append(({var} | derived_names(work, var)) if var else set())
    all_names = set().union(*owned_by)
    out = []
    for i, (ph, _pos) in enumerate(direct_calls):
        start = call_line[i]
        end = call_line[i + 1] if i + 1 < len(direct_calls) else len(lines)
        keep = []
        for li in range(start, end):
            names = set(IDENT_RE.findall(lines[li]))
            if (names & all_names) and not (names & owned_by[i]):
                keep.append('')
            else:
                keep.append(lines[li])
        out.append((ph, '\n'.join(keep)))
    return out


def make_record(phrase, exp, clock, class_name, path, method_name):
    rec = {
        'phrase': phrase,
        'expect': exp.to_dict(),
        'source_class': class_name,
        'file': os.path.relpath(path),
        'method': method_name,
    }
    if clock:
        rec['config'] = {'clock': clock}
    return rec


def extract_file(path):
    with open(path, encoding='utf-8') as f:
        raw = f.read()
    src = '\n'.join(strip_comments(raw))
    class_m = re.search(r'\bclass\s+([A-Za-z_][A-Za-z0-9_]*)', src)
    class_name = class_m.group(1) if class_m else os.path.basename(path)[:-3]

    records = []
    skipped = []
    methods = extract_test_methods(src)
    helper_params = parse_helper_phrase_params(src)
    lenient = lenient_helper_names(src)

    for method in methods:
        body = method['body']
        clock = detect_clock(body, src)

        def emit(ph, expectation):
            if expectation.confident:
                records.append(make_record(ph, expectation, clock, class_name, path, method['name']))
            else:
                skipped.append((class_name, method['name'], ph, 'no confident expectation'))

        # Self-contained forEach phrase lists: emit each phrase with the block's own expectation, then blank the
        # block (same length, so positions hold) so its assertions don't leak into the reading below. A method can
        # mix a direct route() call with a forEach block; without blanking, the block's expectation binds to the
        # direct call's phrase.
        work = body
        for phrases, block in extract_foreach_blocks(body, helper_params):
            blk_exp = build_expectation(read_body_assertions(block, lenient))
            for ph in phrases:
                emit(ph, blk_exp)
            idx = work.find(block)
            if idx != -1:
                work = work[:idx] + ' ' * len(block) + work[idx + len(block):]

        exp = build_expectation(read_body_assertions(work, lenient))

        # candidate (phrase, extra_args) lists from parameterised sources
        phrase_rows = []  # list of list-of-cells; first cell is the phrase
        vs = find_annotation(src, method, 'ValueSource')
        if vs is not None:
            phrases = parse_value_source(vs)
            if phrases:
                phrase_rows.append([[p] for p in phrases])
        cs = find_annotation(src, method, 'CsvSource')
        if cs is not None:
            rows = parse_csv_source(cs)
            if rows:
                phrase_rows.append(rows)
        ms = find_annotation(src, method, 'MethodSource')
        if ms is not None:
            rows = parse_method_source_rows(src, method)
            if rows:
                phrase_rows.append(rows)

        # A parameterised source whose strings are not routed directly (map keys, templates) is not a phrase list.
        pnames = param_names(method['params'])
        if phrase_rows and pnames and not param_is_routed(body, pnames[0]):
            phrase_rows = []

        direct_calls = route_call_phrases(work)      # [(phrase, pos)]
        helper_calls = helper_call_phrases(work, helper_params)     # [(phrase, kind)]

        if phrase_rows:
            for rows in phrase_rows:
                for cells in rows:
                    emit(cells[0], exp)
        elif len(direct_calls) > 1:
            # Several route() calls in one method: split the body at each call site so each segment's assertions
            # bind to that call's phrase (a sequential-call test asserts a different result per call).
            for ph, text in attributed_segments(work, direct_calls):
                emit(ph, build_expectation(read_body_assertions(text, lenient)))
        elif direct_calls:
            emit(direct_calls[0][0], exp)
        elif helper_calls:
            for ph, _kind in helper_calls:
                emit(ph, exp)

    return records, skipped, class_name


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--json', action='store_true', help='print the records to stdout')
    ap.add_argument('--out', default=os.path.join('build', 'router-test-export.json'))
    args = ap.parse_args(argv)

    if not os.path.isdir(TEST_ROOT):
        print(f"test root not found: {TEST_ROOT}", file=sys.stderr)
        return 2

    all_records = []
    all_skipped = []
    files = []
    for root, _dirs, names in os.walk(TEST_ROOT):
        for name in names:
            if not name.endswith('.kt'):
                continue
            if any(fnmatch.fnmatch(name, g) for g in ROUTER_TEST_GLOBS):
                files.append(os.path.join(root, name))
    files.sort()

    for path in files:
        recs, skipped, _cls = extract_file(path)
        all_records.extend(recs)
        all_skipped.extend(skipped)

    os.makedirs(os.path.dirname(args.out) or '.', exist_ok=True)
    with open(args.out, 'w', encoding='utf-8') as f:
        json.dump({'records': all_records, 'skipped': all_skipped}, f, indent=2, ensure_ascii=False)

    print(f"exported {len(all_records)} route() assertions from {len(files)} files; skipped {len(all_skipped)}")
    if args.json:
        print(json.dumps(all_records, indent=2, ensure_ascii=False))
    return 0


if __name__ == '__main__':
    sys.exit(main())