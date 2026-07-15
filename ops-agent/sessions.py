"""In-process chat session management.

Sessions store user+assistant turn history so the LLM maintains conversational
memory across multiple API calls. Sessions expire after SESSION_EXPIRY_MIN
minutes of inactivity and are purged on the next _get_or_create_session call.
"""

import uuid
from datetime import datetime, timezone

sessions: dict[str, dict] = {}

MAX_SESSION_TURNS = 20
SESSION_EXPIRY_MIN = 30


def _get_or_create_session(session_id: str | None) -> tuple[str, list[dict]]:
    now = datetime.now(timezone.utc)

    stale = [
        sid for sid, s in sessions.items()
        if (now - s["last_active"]).total_seconds() > SESSION_EXPIRY_MIN * 60
    ]
    for sid in stale:
        del sessions[sid]

    if not session_id or session_id not in sessions:
        session_id = session_id or str(uuid.uuid4())[:8]
        sessions[session_id] = {
            "messages":    [],
            "last_active": now,
            "proposals":   [],
            "created_at":  now.isoformat(),
        }

    sessions[session_id]["last_active"] = now
    return session_id, sessions[session_id]["messages"]


def _save_session_turn(
    session_id: str,
    user_message: str,
    assistant_reply: str,
    proposal_ids: list[str],
) -> None:
    if session_id not in sessions:
        return
    sess = sessions[session_id]
    sess["messages"].append({"role": "user",      "content": user_message})
    sess["messages"].append({"role": "assistant",  "content": assistant_reply})
    sess["proposals"].extend(proposal_ids)
    sess["last_active"] = datetime.now(timezone.utc)

    if len(sess["messages"]) > MAX_SESSION_TURNS * 2:
        sess["messages"] = sess["messages"][-(MAX_SESSION_TURNS * 2):]
