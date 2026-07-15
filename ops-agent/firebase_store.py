"""
Firebase Firestore persistence for ops-agent chat sessions.
===========================================================

Architecture — Write-Through Cache
  Memory dict   = PRIMARY read layer  (zero latency, no round-trip)
  Firestore     = DURABLE write layer (survives restarts, shared across users)

  Every save writes to BOTH memory and Firestore.
  Every load checks memory first; on miss it fetches from Firestore.
  If Firebase is unavailable the agent falls back to memory-only seamlessly.

Firestore document structure:
  Collection : ops_agent_sessions
  Document   : {session_id}
    created_at  : str   (ISO-8601)
    last_active : str   (ISO-8601)
    proposals   : list[str]
    messages    : list[{role: str, content: str}]   ← max 40 entries (20 turns)

Setup:
  1. Create a Firebase project at https://console.firebase.google.com
  2. Enable Firestore (Native mode)
  3. Generate a service-account key (Project Settings → Service Accounts → Generate new private key)
  4. Place the JSON file on the host and set:
       FIREBASE_CREDENTIALS_JSON=/path/to/serviceAccountKey.json
       FIREBASE_PROJECT_ID=your-project-id
  5. Add firebase-admin to requirements.txt (already done)

If both env vars are absent firebase is silently disabled — no crash, no warning spam.
"""

import asyncio
import json
import logging
import os
from datetime import datetime, timezone
from typing import Optional

logger = logging.getLogger(__name__)

# ── Module-level state ────────────────────────────────────────────────────────
_db = None
_firebase_enabled = False
SESSIONS_COLLECTION = os.getenv("FIREBASE_COLLECTION", "ops_agent_sessions")


# ── Initialisation (called once at startup) ───────────────────────────────────

def init_firebase() -> bool:
    """Initialise Firebase Admin SDK and Firestore client.

    Returns True if Firebase was initialised successfully, False otherwise.
    Failures are logged but never raised — the agent continues with memory-only.
    """
    global _db, _firebase_enabled

    cred_path  = os.getenv("FIREBASE_CREDENTIALS_JSON", "").strip()
    project_id = os.getenv("FIREBASE_PROJECT_ID", "").strip()

    if not cred_path and not project_id:
        logger.info("Firebase: FIREBASE_CREDENTIALS_JSON and FIREBASE_PROJECT_ID not set — "
                    "using in-memory session store only.")
        return False

    try:
        import firebase_admin
        from firebase_admin import credentials, firestore as fs

        if not firebase_admin._apps:
            if cred_path and os.path.exists(cred_path):
                cred = credentials.Certificate(cred_path)
                firebase_admin.initialize_app(cred)
                logger.info(f"Firebase: initialised with service account key: {cred_path}")
            elif project_id:
                # Application Default Credentials (works on GCP / Cloud Run)
                firebase_admin.initialize_app(options={"projectId": project_id})
                logger.info(f"Firebase: initialised with Application Default Credentials "
                            f"(project: {project_id})")
            else:
                logger.warning("Firebase: FIREBASE_CREDENTIALS_JSON path does not exist "
                               "and no ADC project ID — falling back to memory-only.")
                return False

        _db = fs.client()
        _firebase_enabled = True
        logger.info(f"Firebase Firestore ready — collection: {SESSIONS_COLLECTION}")
        return True

    except ImportError:
        logger.warning("Firebase: firebase-admin package not installed — "
                       "pip install firebase-admin  to enable persistence.")
        return False
    except Exception as exc:
        logger.warning(f"Firebase: initialisation failed ({exc}) — falling back to memory-only.")
        return False


def is_enabled() -> bool:
    """Return True if Firestore is available and active."""
    return _firebase_enabled and _db is not None


# ── CRUD helpers (all async, failures are non-fatal) ─────────────────────────

async def load_session(session_id: str) -> Optional[dict]:
    """Fetch a session document from Firestore.

    Returns the session dict (with 'last_active' as datetime) or None if the
    document does not exist or Firebase is unavailable.
    """
    if not is_enabled():
        return None

    try:
        loop = asyncio.get_event_loop()
        doc_ref = _db.collection(SESSIONS_COLLECTION).document(session_id)
        doc = await loop.run_in_executor(None, doc_ref.get)

        if not doc.exists:
            return None

        data = doc.to_dict()
        # Re-hydrate last_active as a datetime object (agent code expects it)
        raw_ts = data.get("last_active")
        data["last_active"] = (
            datetime.fromisoformat(raw_ts)
            if isinstance(raw_ts, str)
            else datetime.now(timezone.utc)
        )
        return data

    except Exception as exc:
        logger.warning(f"Firebase load_session({session_id}) failed: {exc}")
        return None


async def save_session(session_id: str, session: dict) -> None:
    """Write (upsert) a session document to Firestore.

    Non-blocking — failures are logged and silently swallowed so they never
    interrupt the agent's response path.
    """
    if not is_enabled():
        return

    try:
        loop = asyncio.get_event_loop()
        doc_ref = _db.collection(SESSIONS_COLLECTION).document(session_id)

        last_active = session.get("last_active", datetime.now(timezone.utc))
        payload = {
            "messages":    session.get("messages", []),
            "proposals":   session.get("proposals", []),
            "last_active": last_active.isoformat() if isinstance(last_active, datetime) else str(last_active),
            "created_at":  session.get("created_at", datetime.now(timezone.utc).isoformat()),
        }

        await loop.run_in_executor(None, lambda: doc_ref.set(payload, merge=True))

    except Exception as exc:
        logger.warning(f"Firebase save_session({session_id}) failed: {exc}")


async def delete_session(session_id: str) -> None:
    """Delete a session document from Firestore."""
    if not is_enabled():
        return

    try:
        loop = asyncio.get_event_loop()
        doc_ref = _db.collection(SESSIONS_COLLECTION).document(session_id)
        await loop.run_in_executor(None, doc_ref.delete)
    except Exception as exc:
        logger.warning(f"Firebase delete_session({session_id}) failed: {exc}")


async def list_sessions(limit: int = 100) -> list[dict]:
    """Return the most recently active sessions from Firestore.

    Used by /agent/sessions to show sessions that are in Firestore but not
    currently cached in memory (e.g. from a previous process run).
    """
    if not is_enabled():
        return []

    try:
        loop = asyncio.get_event_loop()

        def _query():
            return list(
                _db.collection(SESSIONS_COLLECTION)
                   .order_by("last_active", direction="DESCENDING")
                   .limit(limit)
                   .stream()
            )

        docs = await loop.run_in_executor(None, _query)
        return [{"session_id": d.id, **d.to_dict()} for d in docs]

    except Exception as exc:
        logger.warning(f"Firebase list_sessions failed: {exc}")
        return []

