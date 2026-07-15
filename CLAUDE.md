# EdgeFabric Atlas — Claude Code Guide

## Multi-Agent System

5 specialist agents cover the full project lifecycle — Jira story to deployed feature.

| Command | Agent | MCP Servers | Responsibility |
|---------|-------|-------------|---------------|
| `/story` | Story Manager | jira, confluence | Story lifecycle, sprint visibility, Confluence docs |
| `/devops` | DevOps Specialist | jenkins, gitlab, azure | CI/CD, pipelines, branches, MRs, Azure infra |
| `/code` | Code Specialist | gitlab (read) | All Java source across 5 Atlas modules |
| `/quality` | Quality Specialist | sonarqube, gitlab | Tests, quality gate, security, MR verdict |
| `/orchestrate` | Orchestrator | — (delegates all) | Multi-step workflow coordination |

> Full directions and workflow playbooks: `.claude/USAGE_GUIDE.md`

---

## Connected MCP Servers

| Server | Connection | Key Config |
|--------|-----------|-----------|
| **jenkins** | Jenkins CI | Job: `job/EPM-ICMP/.../EPM-ICMP-ci-test` |
| **gitlab** | `https://githyd.epam.com` | Project: `epm-icmp/jan2026/edgefabric/atlas/edgefabric` |
| **sonarqube** | `https://sonarhyd.epam.com` | Project key: `EPM-ICMP-ATLAS` |
| **azure** | Azure | Resource group: `epm-icmp` |
| **jira** | `https://jiraeu.epam.com` | Project: `EPMICMPAT`, user: (from your MCP jira config) |
| **confluence** | `https://kb.epam.com` | Space: `EPMICMP`, ATLAS parent page ID: `2744702484` |

---

## Project Resources

- **Jenkins:** `job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test`
- **GitLab:** `epm-icmp/jan2026/edgefabric/atlas/edgefabric` @ `https://githyd.epam.com`
- **SonarQube project key:** `EPM-ICMP-ATLAS` @ `https://sonarhyd.epam.com`
- **Azure resource group:** `epm-icmp`
- **Jira project:** `EPMICMPAT` @ `https://jiraeu.epam.com`
- **Confluence space:** `EPMICMP` @ `https://kb.epam.com` — ATLAS parent page ID: `2744702484`

---

## Atlas Modules

Dependency chain (changes cascade downward — never break `hashing-core` or `consistent-hashing-core` public APIs):

```
hashing-core → consistent-hashing-core → load-balancer-service
                                        ↕ HTTP
                                        cache-node-service ↔ service-registry
```

| Module | Type | Port |
|--------|------|------|
| `hashing-core` | Library JAR | — |
| `consistent-hashing-core` | Library JAR | — |
| `load-balancer-service` | Spring Boot | 8080 |
| `service-registry` | Spring Boot | 8090 |
| `cache-node-service` | Spring Boot | 8081–8083 |

---

## Workflows

| Workflow | Trigger | Agents Involved |
|----------|---------|----------------|
| Story Delivery | `/orchestrate deliver EPMICMPAT-{N}` | Story → Code → Quality → DevOps → Story |
| Bug Fix | `/orchestrate fix bug EPMICMPAT-{N}` | Code → Quality → DevOps → Story |
| Fix Pipeline | `/orchestrate fix pipeline {branch}` | DevOps → Code → Quality |
| Review MR | `/orchestrate review MR-{N}` | DevOps → Code + Quality (parallel) → verdict |
| Sprint Docs | `/orchestrate sprint docs` | Story → Quality → DevOps |
| Health Check | `/orchestrate health check` | DevOps + Quality + Story (parallel) |
| Hotfix | `/orchestrate hotfix EPMICMPAT-{N}` | DevOps → Code → Quality → Story |
| Post-Deploy Verify | `/orchestrate verify deploy` | DevOps → Quality → Story |
| Story Estimation | `/orchestrate estimate EPMICMPAT-{N}` | Story → Code → Quality |
| Quality Debt Cleanup | `/orchestrate quality debt` | Quality → Code → DevOps |
| Release Docs | `/orchestrate release docs {version}` | Story → Quality → DevOps |
| Azure Health | `/orchestrate azure health` | DevOps |
| Deploy to Azure | `/orchestrate deploy {branch}` | DevOps (confirmation required) |

---

## Naming Conventions

| Artifact | Format |
|----------|--------|
| Feature branch | `feature/EPMICMPAT-{N}-{2-4-word-kebab-slug}` |
| Hotfix branch | `hotfix/EPMICMPAT-{N}-{slug}` |
| Commit message | `EPMICMPAT-{N}: {story-title} - {what was done}` |
| MR title | `EPMICMPAT-{N}: {story-title}` |
| Confluence page | `EPMICMPAT-{N}: {story-title} - Implementation` |

---

## Jenkins Branch Encoding

Double-encode `/` when passing branch names to Jenkins tools:

```
develop                              → develop
feature/EPMICMPAT-42-lru-eviction    → feature%252FEPMICMPAT-42-lru-eviction
testing/integration-testing-CN-SR   → testing%252Fintegration-testing-CN-SR
```

---

## Quick Reference

```bash
# Story operations
/story my stories                         # Show assigned Jira stories
/story EPMICMPAT-42                       # Fetch story with AC and subtasks
/story transition EPMICMPAT-42 in review  # Update Jira status

# Code
/code fix NPE in CacheNode.java
/code implement LRU eviction in cache layer
/code review MR-75

# Quality
/quality check gate                       # SonarQube gate status
/quality write tests for CacheServiceImpl
/quality review MR-75 for security

# DevOps
/devops status                            # All pipeline statuses
/devops create MR feature/... to develop
/devops check azure VMs

# Orchestrator (multi-step)
/orchestrate health check
/orchestrate deliver EPMICMPAT-42
/orchestrate fix pipeline testing/integration-testing-CN-SR
/orchestrate review MR-75
```

# currentDate
Today's date is 2026-04-08.
