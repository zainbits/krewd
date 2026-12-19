"""Unit tests for diffs.py: ACP diff items to unified hunks, with the payloads Claude Code and Codex really send."""

from krewd_server import diffs

FILE = "".join(f"line_{i} = {i}\n" for i in range(1, 41))


def test_claude_hunk_with_its_line():
    # Claude Code once the edit ran: both sides of the hunk with context, its first line in `locations`.
    old = "line_27 = 27\nline_28 = 28\nline_29 = 29\nline_30 = 30\nline_31 = 31\nline_32 = 32\nline_33 = 33"
    new = old.replace("line_30 = 30", "line_30 = 300")
    got = diffs.build([{"type": "diff", "path": "/w/notes.py", "oldText": old, "newText": new}],
                      [{"path": "/w/notes.py", "line": 27}])
    assert got == [{
        "path": "/w/notes.py", "adds": 1, "dels": 1,
        "patch": "@@ -27,7 +27,7 @@\n line_27 = 27\n line_28 = 28\n line_29 = 29\n-line_30 = 30\n+line_30 = 300\n"
                 " line_31 = 31\n line_32 = 32\n line_33 = 33",
    }]


def test_several_hunks_of_one_file_shift_the_old_side():
    items = [
        {"type": "diff", "path": "/w/a.py", "oldText": "a\nb", "newText": "a\nx\ny\nb"},
        {"type": "diff", "path": "/w/a.py", "oldText": "m\nn", "newText": "m"},
    ]
    got = diffs.build(items, [{"path": "/w/a.py", "line": 3}, {"path": "/w/a.py", "line": 20}])
    assert len(got) == 1 and (got[0]["adds"], got[0]["dels"]) == (2, 1)
    first, second = diffs.parse(got[0]["patch"])
    assert (first.old_start, first.new_start) == (3, 3)
    assert (second.old_start, second.new_start) == (18, 20)  # two lines were added above it


def test_a_bare_replacement_has_no_numbers():
    # Claude Code before the edit runs, and Codex: no line anywhere.
    got = diffs.build([{"type": "diff", "path": "/w/notes.py", "oldText": "line_3 = 3\n", "newText": "line_3 = 33\n"}],
                      [{"path": "/w/notes.py"}])
    assert got[0]["patch"] == "@@ @@\n-line_3 = 3\n+line_3 = 33"
    assert diffs.unnumbered(got)


def test_new_and_deleted_files():
    new = diffs.build([{"type": "diff", "path": "/w/hello.txt", "oldText": None, "newText": "hello\nworld\n"}])
    assert new == [{"path": "/w/hello.txt", "op": "add", "adds": 2, "dels": 0, "patch": "@@ -1,0 +1,2 @@\n+hello\n+world"}]
    gone = diffs.build([{"type": "diff", "path": "/w/old.txt", "oldText": "a\nb\n", "newText": "", "_meta": {"kind": "delete"}}])
    assert gone == [{"path": "/w/old.txt", "op": "delete", "adds": 0, "dels": 2, "patch": "@@ -1,2 +1,0 @@\n-a\n-b"}]
    empty = diffs.build([{"type": "diff", "path": "/w/empty", "oldText": None, "newText": ""}])
    assert empty == [{"path": "/w/empty", "op": "add", "adds": 0, "dels": 0, "patch": ""}]


def test_a_rename_alone_and_other_content_give_nothing():
    assert diffs.build([{"type": "diff", "path": "/w/b.py", "oldText": "", "newText": "", "_meta": {"kind": "update"}}]) == []
    assert diffs.build([{"type": "content", "content": {"type": "text", "text": "hi"}}]) == []
    assert diffs.build(None) == []


def test_a_whole_file_overwrite_is_cut_into_hunks():
    old = [f"l{i}" for i in range(100)]
    new = list(old)
    new[10] = "changed"
    new[80] = "changed too"
    got = diffs.build([{"type": "diff", "path": "/w/f", "oldText": "\n".join(old), "newText": "\n".join(new)}])
    hunks = diffs.parse(got[0]["patch"])
    assert len(hunks) == 2 and (got[0]["adds"], got[0]["dels"]) == (2, 2)
    assert all(len(h.rows) == 8 for h in hunks)  # 3 lines of context each side


def test_limits():
    long = "\n".join(f"row {i}" for i in range(diffs.MAX_LINES + 50))
    got = diffs.build([{"type": "diff", "path": "/w/big.txt", "oldText": None, "newText": long},
                       {"type": "diff", "path": "/w/after.txt", "oldText": None, "newText": "x"}])
    assert got[0]["adds"] == diffs.MAX_LINES + 50 and got[0]["cut"] == 50
    assert len(got[0]["patch"].split("\n")) == diffs.MAX_LINES + 1  # the header
    assert got[1]["patch"] == "" and got[1]["cut"] == 1  # nothing after the cut is kept
    side = "\n".join(str(i) for i in range(diffs.MAX_INPUT_LINES))
    big = diffs.build([{"type": "diff", "path": "/w/huge", "oldText": side, "newText": side + "\nmore"}])
    assert big == [{"path": "/w/huge", "patch": "", "adds": 0, "dels": 0, "big": True}]
    wide = diffs.build([{"type": "diff", "path": "/w/min.js", "oldText": None, "newText": "x" * 5000}])
    assert len(wide[0]["patch"].split("\n")[1]) == diffs.MAX_LINE_CHARS + 1


def test_parse_and_render_round_trip():
    patch = "@@ -3,2 +3,3 @@\n a\n+b\n c\n@@ @@\n-x\n+y"
    assert diffs.render(diffs.parse(patch)) == patch
    assert diffs.parse("") == []


def test_locate_finds_the_lines_in_the_file(tmp_path):
    path = tmp_path / "notes.py"
    path.write_text(FILE.replace("line_3 = 3\n", "line_3 = 33\nextra = 1\n").replace("line_30 = 30\n", "line_30 = 300\n"))
    # Codex: hunks with a line of context, no numbers.
    built = diffs.build([
        {"type": "diff", "path": str(path), "oldText": "line_2 = 2\nline_3 = 3\nline_4 = 4\n",
         "newText": "line_2 = 2\nline_3 = 33\nextra = 1\nline_4 = 4\n", "_meta": {"kind": "update"}},
        {"type": "diff", "path": str(path), "oldText": "line_29 = 29\nline_30 = 30\nline_31 = 31\n",
         "newText": "line_29 = 29\nline_30 = 300\nline_31 = 31\n", "_meta": {"kind": "update"}},
    ])
    assert diffs.unnumbered(built)
    first, second = diffs.parse(diffs.locate(built, "new")[0]["patch"])
    assert (first.old_start, first.new_start) == (2, 2)
    assert (second.old_start, second.new_start) == (29, 30)


def test_locate_before_the_edit_uses_the_old_lines(tmp_path):
    path = tmp_path / "notes.py"
    path.write_text(FILE)
    built = diffs.build([{"type": "diff", "path": str(path), "oldText": "line_30 = 30\n", "newText": "line_30 = 300\n"}])
    (hunk,) = diffs.parse(diffs.locate(built, "old")[0]["patch"])
    assert (hunk.old_start, hunk.new_start) == (30, 30)


def test_locate_leaves_what_it_cannot_place(tmp_path):
    path = tmp_path / "twice.txt"
    path.write_text("x\ny\nx\ny\n")
    twice = diffs.build([{"type": "diff", "path": str(path), "oldText": "a", "newText": "x"}])
    assert diffs.locate(twice, "new") == twice  # there twice: no guess
    missing = diffs.build([{"type": "diff", "path": str(tmp_path / "nope.txt"), "oldText": "a", "newText": "b"}])
    assert diffs.locate(missing, "new") == missing
    relative = diffs.build([{"type": "diff", "path": "twice.txt", "oldText": "a", "newText": "b"}])
    assert diffs.locate(relative, "new") == relative
    binary = tmp_path / "bin"
    binary.write_bytes(b"\0\1\2b\n")
    assert diffs.unnumbered(diffs.locate(diffs.build([{"type": "diff", "path": str(binary), "oldText": "a", "newText": "b"}]), "new"))


def test_trim_drops_long_patches_only():
    entries = diffs.build([{"type": "diff", "path": "/w/a", "oldText": None, "newText": "x\n" * 400},
                           {"type": "diff", "path": "/w/b", "oldText": "a", "newText": "b"}])
    out, changed = diffs.trim(entries, 600)
    assert changed and out[0]["patch"] == "" and out[0]["trimmed"] and out[0]["adds"] == 400
    assert out[1] == entries[1]
    assert diffs.trim(out, 600) == (out, False)
