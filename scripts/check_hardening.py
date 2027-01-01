#!/usr/bin/env python3
"""Deterministic Kotlin AST-style complexity checker for Hardening v3.2.

Fallback for detekt 1.23.8 (compiled with Kotlin 2.0.21, incompatible with
Kotlin 2.1.0 at runtime). Uses a Kotlin tokenizer (stripping line and nested
block comments, strings, raw strings, char literals, and backticked
identifiers) and balanced-delimiter structural analysis.

Matches detekt defaults for contract DTOs: LongParameterList ignores
`data class` primary constructors while enforcing <= 5 on all functions and
non-data class constructors. Multiline raw string lines count toward
LongMethod/LargeClass (without parsing their contents as code).
"""

from __future__ import annotations

import sys
from dataclasses import dataclass
from pathlib import Path

LONG_METHOD_PROD = 30
LONG_METHOD_TEST = 45
LONG_PARAMETER_LIST = 5
NESTED_BLOCK_DEPTH = 4
CYCLOMATIC_COMPLEX_METHOD = 15
LARGE_CLASS = 350

CONTROL_KEYWORDS = frozenset(
    {"if", "else", "for", "while", "do", "when", "try", "catch", "finally"}
)
CLASS_KEYWORDS = frozenset({"class", "interface", "object"})
HEADER_MODIFIERS = frozenset(
    {
        "public", "private", "protected", "internal", "override", "open",
        "abstract", "final", "sealed", "data", "enum", "inner", "value",
        "inline", "noinline", "crossinline", "infix", "operator", "suspend",
        "tailrec", "external", "expect", "actual", "annotation", "fun",
        "val", "var", "const", "lateinit", "companion",
    }
)
MULTI_CHAR_OPS = ("===", "!==", "->", "&&", "||", "==", "!=", "<=", ">=", "?:", "?.", "::", "..")
DECL_STOP_KEYWORDS = frozenset({"fun", "class", "interface", "object", "val", "var", "package", "import"})


@dataclass(frozen=True)
class Token:
    kind: str
    value: str
    line: int


@dataclass(frozen=True)
class Violation:
    path: str
    line: int
    rule: str
    symbol: str
    value: int
    limit: int


@dataclass
class Stats:
    prod_files: int = 0
    test_files: int = 0
    functions: int = 0
    classes: int = 0
    max_long_method_prod: int = 0
    max_long_method_test: int = 0
    max_params: int = 0
    max_nesting: int = 0
    max_cc: int = 0
    max_class: int = 0


class KotlinLexer:
    """Tokenizer handling Kotlin comments, strings, templates, and backticks."""

    def __init__(self, source: str) -> None:
        self.src = source
        self.n = len(source)
        self.i = 0
        self.line = 1
        self.tokens: list[Token] = []
        self.string_stack: list[tuple[bool, int]] = []

    def tokenize(self) -> list[Token]:
        while self.i < self.n:
            ch = self.src[self.i]
            if self._try_skip_trivia(ch):
                continue
            if self._try_scan_literal(ch):
                continue
            if self._try_scan_brace(ch):
                continue
            self._scan_code_token(ch)
        return self.tokens

    def _advance(self, count: int = 1) -> None:
        end = min(self.i + count, self.n)
        self.line += self.src.count("\n", self.i, end)
        self.i = end

    def _try_skip_trivia(self, ch: str) -> bool:
        if ch in " \t\r\n":
            self._advance()
            return True
        if ch == "/" and self.src.startswith("//", self.i):
            nl = self.src.find("\n", self.i)
            self._advance((self.n if nl == -1 else nl) - self.i)
            return True
        if ch == "/" and self.src.startswith("/*", self.i):
            self._skip_block_comment()
            return True
        return False

    def _skip_block_comment(self) -> None:
        depth = 1
        self._advance(2)
        while self.i < self.n and depth > 0:
            if self.src.startswith("/*", self.i):
                depth += 1
                self._advance(2)
            elif self.src.startswith("*/", self.i):
                depth -= 1
                self._advance(2)
            else:
                self._advance()

    def _try_scan_literal(self, ch: str) -> bool:
        if ch == '"' and self.src.startswith('"""', self.i):
            self._scan_string_body(raw=True, start_line=self.line, skip_open=3)
            return True
        if ch == '"':
            self._scan_string_body(raw=False, start_line=self.line, skip_open=1)
            return True
        if ch == "'":
            self._scan_char()
            return True
        if ch == "`":
            self._scan_backtick()
            return True
        return False

    def _emit_string_segment(self, start: int, end: int, start_line: int) -> None:
        line_no = start_line
        for raw_line in self.src[start:end].split("\n"):
            if raw_line.strip():
                self.tokens.append(Token("STRING", '""', line_no))
            line_no += 1

    def _scan_string_body(self, raw: bool, start_line: int, skip_open: int) -> None:
        self._advance(skip_open)
        seg_start = self.i
        seg_line = self.line
        while self.i < self.n:
            if self.src.startswith("${", self.i):
                if raw:
                    self._emit_string_segment(seg_start, self.i, seg_line)
                else:
                    self.tokens.append(Token("STRING", '""', start_line))
                self.tokens.append(Token("PUNCT", "{", self.line))
                self.string_stack.append((raw, 1))
                self._advance(2)
                return
            if raw and self._at_raw_string_end():
                self._emit_string_segment(seg_start, self.i, seg_line)
                if not self.tokens or self.tokens[-1].kind != "STRING" or self.tokens[-1].line < start_line:
                    self.tokens.append(Token("STRING", '""', start_line))
                self._advance(3)
                return
            if not raw and self.src[self.i] == "\\":
                self._advance(2)
                continue
            if not raw and self.src[self.i] == '"':
                self.tokens.append(Token("STRING", '""', start_line))
                self._advance(1)
                return
            self._advance()

    def _at_raw_string_end(self) -> bool:
        if not self.src.startswith('"""', self.i):
            return False
        return self.i + 3 >= self.n or self.src[self.i + 3] != '"'

    def _scan_char(self) -> None:
        start_line = self.line
        self._advance(1)
        while self.i < self.n:
            if self.src[self.i] == "\\":
                self._advance(2)
                continue
            if self.src[self.i] == "'":
                self._advance(1)
                break
            self._advance()
        self.tokens.append(Token("CHAR", "''", start_line))

    def _scan_backtick(self) -> None:
        start = self.i
        start_line = self.line
        self._advance(1)
        end = self.src.find("`", self.i)
        if end == -1:
            self._advance(self.n - self.i)
        else:
            self._advance(end - self.i + 1)
        self.tokens.append(Token("IDENT", self.src[start:self.i], start_line))

    def _try_scan_brace(self, ch: str) -> bool:
        if not self.string_stack:
            return False
        raw, depth = self.string_stack[-1]
        if ch == "{":
            self.string_stack[-1] = (raw, depth + 1)
            self.tokens.append(Token("PUNCT", "{", self.line))
            self._advance(1)
            return True
        if ch == "}":
            self.tokens.append(Token("PUNCT", "}", self.line))
            if depth == 1:
                self.string_stack.pop()
                self._scan_string_body(raw=raw, start_line=self.line, skip_open=1)
            else:
                self.string_stack[-1] = (raw, depth - 1)
                self._advance(1)
            return True
        return False

    def _scan_code_token(self, ch: str) -> None:
        start_line = self.line
        if ch.isalnum() or ch == "_":
            start = self.i
            while self.i < self.n and (self.src[self.i].isalnum() or self.src[self.i] == "_"):
                self.i += 1
            self.tokens.append(Token("IDENT", self.src[start:self.i], start_line))
            return
        for op in MULTI_CHAR_OPS:
            if self.src.startswith(op, self.i):
                self.tokens.append(Token("OP", op, start_line))
                self._advance(len(op))
                return
        self.tokens.append(Token("PUNCT", ch, start_line))
        self._advance(1)


def match_delim(tokens: list[Token], start: int, open_ch: str, close_ch: str) -> int:
    depth = 0
    for idx in range(start, len(tokens)):
        val = tokens[idx].value
        if val == open_ch:
            depth += 1
        elif val == close_ch:
            depth -= 1
            if depth == 0:
                return idx
    return -1


def skip_angles(tokens: list[Token], idx: int) -> int:
    if idx >= len(tokens) or tokens[idx].value != "<":
        return idx
    end = match_delim(tokens, idx, "<", ">")
    return idx if end == -1 else end + 1


def count_params(tokens: list[Token], open_paren: int, close_paren: int) -> int:
    if close_paren <= open_paren + 1:
        return 0
    depth_paren = depth_angle = depth_brack = depth_brace = 0
    count = 0
    has_token = False
    for tok in tokens[open_paren + 1 : close_paren]:
        v = tok.value
        if v == "(":
            depth_paren += 1
        elif v == ")":
            depth_paren -= 1
        elif v == "<":
            depth_angle += 1
        elif v == ">":
            depth_angle = max(0, depth_angle - 1)
        elif v == "[":
            depth_brack += 1
        elif v == "]":
            depth_brack -= 1
        elif v == "{":
            depth_brace += 1
        elif v == "}":
            depth_brace -= 1
        elif v == "," and not (depth_paren or depth_angle or depth_brack or depth_brace):
            if has_token:
                count += 1
                has_token = False
            continue
        has_token = True
    return count + (1 if has_token else 0)


def count_code_lines(tokens: list[Token], start: int, end: int) -> int:
    return len({tok.line for tok in tokens[start:end]})


def find_header_body(tokens: list[Token], idx: int) -> tuple[str, int, int]:
    """Return ('block'|'expr'|'none', start_idx, end_idx) after a fun signature."""
    n = len(tokens)
    while idx < n:
        v = tokens[idx].value
        if v == "(":
            end = match_delim(tokens, idx, "(", ")")
            idx = n if end == -1 else end + 1
            continue
        if v == "<":
            next_idx = skip_angles(tokens, idx)
            idx = idx + 1 if next_idx == idx else next_idx
            continue
        if v == "{":
            end = match_delim(tokens, idx, "{", "}")
            return ("block", idx + 1, n if end == -1 else end)
        if v == "=":
            return ("expr", idx + 1, find_expr_end(tokens, idx + 1))
        if v == ";" or (tokens[idx].kind == "IDENT" and v in DECL_STOP_KEYWORDS):
            return ("none", idx, idx)
        if v == "}":
            return ("none", idx, idx)
        idx += 1
    return ("none", n, n)


def find_expr_end(tokens: list[Token], start: int) -> int:
    depth = 0
    idx = start
    n = len(tokens)
    expr_line = tokens[start - 1].line
    while idx < n:
        tok = tokens[idx]
        v = tok.value
        if v in ("{", "(", "["):
            depth += 1
        elif v in ("}", ")", "]"):
            if depth == 0:
                return idx
            depth -= 1
        elif depth == 0 and v == ";":
            return idx
        elif depth == 0 and tok.line > expr_line and _starts_next_decl(tokens, idx):
            return idx
        idx += 1
    return n


def _starts_next_decl(tokens: list[Token], idx: int) -> bool:
    tok = tokens[idx]
    prev_line = tokens[idx - 1].line
    if tok.line == prev_line:
        return False
    prev_val = tokens[idx - 1].value
    if prev_val in {"=", ".", "?.", ":", ",", "+", "-", "*", "/", "&&", "||", "->", "("}:
        return False
    return tok.value == "@" or (tok.kind == "IDENT" and (tok.value in DECL_STOP_KEYWORDS or tok.value in HEADER_MODIFIERS))


def _update_pending_control(
    tokens: list[Token], idx: int, prev_ident: str,
) -> tuple[str | None, int]:
    val = tokens[idx].value
    if val not in CONTROL_KEYWORDS:
        return None, 0
    is_else_if = val == "if" and prev_ident == "else"
    kind = "elseif" if is_else_if else ("when" if val == "when" else "control")
    cc_add = 1 if val in {"if", "for", "while", "catch"} else 0
    return kind, cc_add


def analyze_body_complexity(tokens: list[Token], start: int, end: int) -> tuple[int, int]:
    stack: list[str] = []
    depth = 0
    max_depth = 0
    cc = 1
    pending: str | None = None
    in_when_else = False
    prev_ident = ""
    idx = start
    while idx < end:
        tok = tokens[idx]
        v = tok.value
        if tok.kind == "IDENT":
            new_pending, cc_add = _update_pending_control(tokens, idx, prev_ident)
            cc += cc_add
            if new_pending is not None:
                pending = new_pending
            elif stack and stack[-1] == "when" and v == "else":
                in_when_else = True
            prev_ident = v
        elif v in ("&&", "||"):
            cc += 1
        elif v == "->":
            if stack and stack[-1] == "when":
                if not in_when_else:
                    cc += 1
                in_when_else = False
        elif v == "{":
            frame = pending or "other"
            pending = None
            stack.append(frame)
            if frame in ("control", "when"):
                depth += 1
                max_depth = max(max_depth, depth)
            in_when_else = False
        elif v == "}" and stack:
            frame = stack.pop()
            if frame in ("control", "when"):
                depth -= 1
            in_when_else = False
        elif v == ";" and not (stack and stack[-1] == "when"):
            pending = None
        if tok.kind != "IDENT":
            if v not in (".", "?."):
                prev_ident = ""
        idx += 1
    return max_depth, cc


def _skip_fun_header_to_paren(tokens: list[Token], idx: int) -> tuple[str, int]:
    idx = skip_angles(tokens, idx + 1)
    name = "<anonymous>"
    while idx < len(tokens):
        tok = tokens[idx]
        if tok.value == "(":
            return name, idx
        if tok.value in ("{", "=", ";"):
            return name, -1
        if tok.kind == "IDENT":
            name = tok.value
        idx += 1
    return name, -1


def check_function(
    path_str: str, tokens: list[Token], fun_idx: int, is_test: bool,
    stats: Stats, violations: list[Violation],
) -> None:
    if fun_idx + 1 < len(tokens) and tokens[fun_idx + 1].value == "interface":
        return
    name, open_paren = _skip_fun_header_to_paren(tokens, fun_idx)
    if open_paren == -1:
        return
    close_paren = match_delim(tokens, open_paren, "(", ")")
    if close_paren == -1:
        return
    line = tokens[fun_idx].line
    params = count_params(tokens, open_paren, close_paren)
    stats.functions += 1
    stats.max_params = max(stats.max_params, params)
    if params > LONG_PARAMETER_LIST:
        violations.append(Violation(path_str, line, "LongParameterList", name, params, LONG_PARAMETER_LIST))
    kind, b_start, b_end = find_header_body(tokens, close_paren + 1)
    if kind == "none":
        return
    loc = count_code_lines(tokens, b_start, b_end)
    limit = LONG_METHOD_TEST if is_test else LONG_METHOD_PROD
    if is_test:
        stats.max_long_method_test = max(stats.max_long_method_test, loc)
    else:
        stats.max_long_method_prod = max(stats.max_long_method_prod, loc)
    if loc > limit:
        violations.append(Violation(path_str, line, "LongMethod", name, loc, limit))
    nesting, cc = analyze_body_complexity(tokens, b_start, b_end)
    stats.max_nesting = max(stats.max_nesting, nesting)
    stats.max_cc = max(stats.max_cc, cc)
    if nesting > NESTED_BLOCK_DEPTH:
        violations.append(Violation(path_str, line, "NestedBlockDepth", name, nesting, NESTED_BLOCK_DEPTH))
    if cc > CYCLOMATIC_COMPLEX_METHOD:
        violations.append(Violation(path_str, line, "CyclomaticComplexMethod", name, cc, CYCLOMATIC_COMPLEX_METHOD))


def check_class(
    path_str: str, tokens: list[Token], kw_idx: int,
    stats: Stats, violations: list[Violation],
) -> None:
    if kw_idx > 0 and tokens[kw_idx - 1].value == "::":
        return
    kw = tokens[kw_idx].value
    if kw == "object" and kw_idx > 0 and tokens[kw_idx - 1].value == "companion":
        return
    idx = kw_idx + 1
    if idx >= len(tokens) or tokens[idx].kind != "IDENT":
        return
    name = tokens[idx].value
    line = tokens[kw_idx].line
    idx = skip_angles(tokens, idx + 1)
    open_paren = _find_primary_ctor_paren(tokens, idx)
    is_data_class = kw == "class" and kw_idx > 0 and tokens[kw_idx - 1].value == "data"
    if open_paren != -1:
        close_paren = match_delim(tokens, open_paren, "(", ")")
        if close_paren != -1:
            if not is_data_class:
                params = count_params(tokens, open_paren, close_paren)
                stats.max_params = max(stats.max_params, params)
                if params > LONG_PARAMETER_LIST:
                    violations.append(Violation(path_str, line, "LongParameterList", f"{name}.<init>", params, LONG_PARAMETER_LIST))
            idx = close_paren + 1
    body_open = _find_class_body_open(tokens, idx)
    stats.classes += 1
    if body_open == -1:
        return
    body_close = match_delim(tokens, body_open, "{", "}")
    if body_close == -1:
        return
    loc = count_code_lines(tokens, body_open + 1, body_close)
    stats.max_class = max(stats.max_class, loc)
    if loc > LARGE_CLASS:
        violations.append(Violation(path_str, line, "LargeClass", name, loc, LARGE_CLASS))


def _find_primary_ctor_paren(tokens: list[Token], idx: int) -> int:
    while idx < len(tokens):
        v = tokens[idx].value
        if v == "(":
            return idx
        if v in ("{", ":", ";", "="):
            return -1
        if tokens[idx].kind == "IDENT" and v == "constructor":
            idx += 1
            continue
        if v == "@":
            idx += 1
            if idx < len(tokens) and tokens[idx].kind == "IDENT":
                idx += 1
            if idx < len(tokens) and tokens[idx].value == "(":
                end = match_delim(tokens, idx, "(", ")")
                idx = len(tokens) if end == -1 else end + 1
            continue
        if tokens[idx].kind == "IDENT" and v in HEADER_MODIFIERS:
            idx += 1
            continue
        return -1
    return -1


def _find_class_body_open(tokens: list[Token], idx: int) -> int:
    while idx < len(tokens):
        v = tokens[idx].value
        if v == "{":
            return idx
        if v == "(":
            end = match_delim(tokens, idx, "(", ")")
            idx = len(tokens) if end == -1 else end + 1
            continue
        if v == "<":
            next_idx = skip_angles(tokens, idx)
            idx = idx + 1 if next_idx == idx else next_idx
            continue
        if v == ";" or v == "}":
            return -1
        if tokens[idx].kind == "IDENT" and v in DECL_STOP_KEYWORDS:
            return -1
        idx += 1
    return -1


def analyze_file(path: Path, root: Path, stats: Stats, violations: list[Violation]) -> None:
    rel = path.relative_to(root).as_posix()
    is_test = "/src/test/" in rel
    if is_test:
        stats.test_files += 1
    else:
        stats.prod_files += 1
    tokens = KotlinLexer(path.read_text(encoding="utf-8")).tokenize()
    for idx, tok in enumerate(tokens):
        if tok.kind != "IDENT":
            continue
        if tok.value == "fun":
            check_function(rel, tokens, idx, is_test, stats, violations)
        elif tok.value in CLASS_KEYWORDS:
            check_class(rel, tokens, idx, stats, violations)


def collect_kotlin_files(root: Path) -> list[Path]:
    files: list[Path] = []
    for sub in sorted(root.iterdir()):
        if not sub.is_dir() or sub.name.startswith("."):
            continue
        for src_kind in ("main", "test"):
            kt_dir = sub / "src" / src_kind / "kotlin"
            if kt_dir.is_dir():
                files.extend(sorted(kt_dir.rglob("*.kt")))
    return files


def main() -> int:
    root = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else Path.cwd()
    files = collect_kotlin_files(root)
    if not files:
        print(f"ERROR: No Kotlin source files found under {root}", file=sys.stderr)
        return 1
    stats = Stats()
    violations: list[Violation] = []
    for path in files:
        analyze_file(path, root, stats, violations)
    print(
        f"Hardening v3.2 scan: prod_files={stats.prod_files} test_files={stats.test_files} "
        f"functions={stats.functions} classes={stats.classes} "
        f"max(LongMethod prod={stats.max_long_method_prod}/{LONG_METHOD_PROD} "
        f"test={stats.max_long_method_test}/{LONG_METHOD_TEST} "
        f"Params={stats.max_params}/{LONG_PARAMETER_LIST} "
        f"Nesting={stats.max_nesting}/{NESTED_BLOCK_DEPTH} "
        f"CC={stats.max_cc}/{CYCLOMATIC_COMPLEX_METHOD} "
        f"LargeClass={stats.max_class}/{LARGE_CLASS})"
    )
    if violations:
        for v in violations:
            print(f"{v.path}:{v.line}: [{v.rule}] {v.symbol} = {v.value} (limit {v.limit})", file=sys.stderr)
        print(f"FAIL: {len(violations)} Hardening v3.2 violation(s) found.", file=sys.stderr)
        return 1
    print("PASS: 0 Hardening v3.2 violations.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
