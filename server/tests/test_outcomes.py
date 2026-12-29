from krewd_server.outcomes import classify


def test_completion_is_explicit():
    assert classify("end_turn").job_status == "done"
    assert classify("cancelled", stopped=True).job_status == "cancelled"
    for reason in ("max_tokens", "max_turn_requests", "refusal", "cancelled", "unknown", "error"):
        assert classify(reason).job_status == "error"
    assert classify("error", "You've hit your usage limit.").kind == "quota"
    assert classify("error", "Please sign in").kind == "login"
