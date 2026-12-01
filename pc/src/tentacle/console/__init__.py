"""Optional Claude Code console: a relay that serves the web console and a
computer-side agent that lists live Claude Code sessions, streams their
transcripts and types messages into sessions running inside tmux.

Contract and setup: docs/CONSOLE.md. Third-party dependency (`websockets`) is
declared as the `console` extra and imported only by `relay.py` and `agent.py`.
"""
