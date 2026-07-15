# EdgeFabric Atlas — GitHub Copilot CLI Instructions

> This file mirrors the agent guidance in [`AGENTS.md`](../AGENTS.md) and [`CLAUDE.md`](../CLAUDE.md), adapted for **GitHub Copilot CLI**. Both clients (Copilot CLI and Claude Code) coexist via parallel config layers — `.claude/` for Claude Code, `.copilot/` + `.github/` for Copilot CLI. Shared MCP servers live under `.claude/mcp-servers/`.

## Project Snapshot

EdgeFabric Atlas is a **distributed in-memory caching system** on Azure. Five Maven modules:

```
hashing-core → consistent-hashing-core → load-balancer-service
                                        ↕ HTTP
                                        cache-node-service ↔ service-registry
```

| Module | Type | Port |
|---|---|---|
| `hashing-core` | Library JAR | — |
| `consistent-hashing-core` | Library JAR | — |
| `load-balancer-service` | Spring Boot | 8080 |
| `service-registry` | Spring Boot | 8090 |
| `cache-node-service` | Spring Boot | 8081–8083 |

**Tech stack:** Java 21, Spring Boot 3.4.1, Maven multi-module, JUnit 5, JaCoCo, Docker Compose, Jenkins CI/CD, SonarQube, GitLab.

**Module-level context** lives in each module's own `AGENTS.md` (e.g. `cache-node-service/AGENTS.md`). Read them before editing module code.

## How Copilot CLI Plugs Into the Atlas Tooling

| Copilot CLI Concept | Source | Notes |
|---|---|---|
| **Custom Instructions** | `AGENTS.md` (root + per-module) + this file | Read at session start |
| **MCP Servers** | `.copilot/mcp-config.json` | Mirrors `.mcp.json` + `.claude/settings.json`; spawns the same Node.js servers under `.claude/mcp-servers/*.mjs` |
| **Custom Agents** | `.copilot/agents/` ✅ | Adapted from `.claude/agents/*.md` (10 agents) |
| **Skills** | `.copilot/skills/` ✅ | Adapted from `.claude/skills/` (9 utility) + `.claude/commands/` (10 workflow/agent shims) |
| **Workflows / Playbooks** | `.copilot/playbooks/` ✅ | Markdown re-encoding of `.claude/agents/workflows/*.yaml` (6 playbooks) |
| **Hooks** | `.copilot/hooks/git/` ✅ | Git pre-commit (`secret-scan`, `protect-core-libs`); replaces tool-use hooks |
| **Memory** | `.copilot/memory/` ✅ | Mirrors `.claude/agent-memory/` (3 agents, 7 files) |

## MCP Servers (Phase 1 ✅)

Configured in `.copilot/mcp-config.json`. Six servers, identical to Claude Code:

| Server | Purpose | Source |
|---|---|---|
| `jira` | Jira issues, transitions, sprints | `.claude/mcp-servers/jira-mcp.mjs` |
| `confluence` | Confluence pages | `.claude/mcp-servers/confluence-mcp.mjs` |
| `jenkins` | Pipelines, builds, console logs | `.claude/mcp-servers/jenkins-mcp.mjs` |
| `sonarqube` | Quality gate, issues, hotspots | `.claude/mcp-servers/sonar-mcp.mjs` |
| `gitlab` | MRs, branches, repo ops | `npx @zereight/mcp-gitlab` |
| `azure` | Azure resources | `npx @azure/mcp` |

Verify with `/mcp` after first launch. Credentials live in `.claude/.env` and `.claude/settings.json` (gitignored).

## Naming Conventions

| Artifact | Format |
|---|---|
| Feature branch | `feature/EPMICMPAT-{N}-{kebab-slug}` |
| Hotfix branch | `hotfix/EPMICMPAT-{N}-{slug}` |
| Refactor branch | `refactor/EPMICMPAT-{N}-{slug}` |
| Commit message | `EPMICMPAT-{N}: {story-title} - {what was done}` |
| MR title | `EPMICMPAT-{N}: {story-title}` |
| Confluence page | `EPMICMPAT-{N}: {story-title} - Implementation` |

## Project Resources

- **Jenkins:** `job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test`
- **GitLab:** `epm-icmp/jan2026/edgefabric/atlas/edgefabric` @ `https://githyd.epam.com`
- **SonarQube:** project key `EPM-ICMP-ATLAS` @ `https://sonarhyd.epam.com`
- **Jira:** project `EPMICMPAT` @ `https://jiraeu.epam.com`
- **Confluence:** space `EPMICMP` @ `https://kb.epam.com` — ATLAS parent page ID `2744702484`

## Working Conventions

- **Always confirm Jira context** before coding (`jira_get_issue` for the ticket).
- **Never break public APIs** of `hashing-core` or `consistent-hashing-core` — every dependent module will fail.
- **TDD-first** for new behavior in Spring Boot modules.
- **Run `mvn -pl <module> verify`** before claiming a fix is done.
- **Quality gate must pass** (SonarQube) before MR.
- **All commits include `Co-authored-by: Copilot <...>` trailer** when generated through Copilot CLI.

## Migration Status (EPMICMPAT-236)

| Phase | Status |
|---|---|
| 1 — MCP config + instructions | ✅ Done |
| 2 — `jira-mcp.mjs` fallback patch | ✅ Done |
| 3 — Agent conversion | ✅ Done |
| 4 — Skill conversion | ✅ Done |
| 5 — Workflows → playbooks | ⏳ Pending |
| 6 — Slash commands → skills | ⏳ Pending |
| 7 — Hooks → git pre-commit | ⏳ Pending |
| 8 — Agent memory migration | ⏳ Pending |
