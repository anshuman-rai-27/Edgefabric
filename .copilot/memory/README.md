# Atlas Agent Memory Registry (Copilot CLI variant)

Persistent project knowledge for agents - facts, gotchas, recurring fixes, deployment quirks. Each agent reads its own `MEMORY.md` at the start of a task and may reference linked project notes.

## Layout

```
.copilot/memory/
  guardian/
    MEMORY.md
    project_release-v3-gate-failure.md
  pipeline-ops/
    MEMORY.md
    project_cache_node_registration.md
    project_manual_images.md
  tester/
    MEMORY.md
    project_us71-metrics.md
```

## Folder name mapping (legacy -> current)

| .claude legacy | .copilot current |
|---|---|
| atlas-orchestrator | _skip_ |
| code-specialist | coder |
| devops-specialist | pipeline-ops |
| guardian | guardian |
| quality-specialist | guardian |
| story-manager | analyst |
| tdd-test-architect | tester |

> **Source of truth:** `.claude/agent-memory/` - regenerate this whole tree via `scripts/convert-memory-to-copilot.ps1` (do not hand-edit `.copilot/memory/`).
