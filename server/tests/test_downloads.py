from pathlib import Path

from krewd_server.downloads import Downloads, clean_name


def test_a_ticket_works_once_and_only_for_its_minute(tmp_path: Path):
    f = tmp_path / "a.txt"
    f.write_text("hi")
    now = [100.0]
    d = Downloads(ttl=60, clock=lambda: now[0])
    t = d.issue(f, "a.txt", "text/plain")
    assert d.redeem(t).path == f
    assert d.redeem(t) is None
    late = d.issue(f, "a.txt", "text/plain")
    now[0] += 61
    assert d.redeem(late) is None
    assert d.redeem("") is None


def test_save_as_names_have_no_folders():
    assert clean_name("../../etc/passwd") == "passwd"
    assert clean_name("a\\b\\c.pdf") == "c.pdf"
    assert clean_name("bad\nname.txt") == "badname.txt"
    assert clean_name("..") is None and clean_name(None) is None
