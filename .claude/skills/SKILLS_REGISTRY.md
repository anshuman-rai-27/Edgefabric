# Atlas Skills Registry

Central discovery index for all available skills. Each agent references this file to determine which skill to invoke for a given operation.

## How Agents Invoke Skills

Within an agent's responsibilities, a skill invocation means: **read the named skill's `SKILL.md` steps and execute them procedurally** using your available tools.

Each skill's `SKILL.md` lives at `.claude/skills/{skill-name}/SKILL.md`.

---

## Registry

| Skill | Type | Invoked By | When to Use |
|-------|------|-----------|------------|
| [`sonarqube-gate-summary`](sonarqube-gate-summary/SKILL.md) | quality-check | guardian | Any SonarQube quality gate check — post-build, MR review, health check |
| [`jenkins-branch-status`](jenkins-branch-status/SKILL.md) | ci-cd | pipeline-ops | Pipeline status check, build failure diagnosis |
| [`gitlab-mr-review`](gitlab-mr-review/SKILL.md) | code-review | pipeline-ops | Pre-merge MR review — diff summary, risk assessment, checklist |
| [`jira-story-snapshot`](jira-story-snapshot/SKILL.md) | project-mgmt | analyst | Story fetch and readiness classification before any workflow |
| [`jira-transition`](jira-transition/SKILL.md) | project-mgmt | analyst, pipeline-ops, reviewer | Any Jira status transition or comment posting |
| [`git-commit-push`](git-commit-push/SKILL.md) | ci-cd | pipeline-ops | Git stage (files only), commit message generation, push to remote |
| [`maven-test-runner`](maven-test-runner/SKILL.md) | testing | tester, coder | Run Maven tests for Atlas modules, extract coverage report |
| [`confluence-publish`](confluence-publish/SKILL.md) | documentation | reviewer | Publish plan/requirement/architecture page to KB under Atlas parent |
| [`pipeline-monitor`](pipeline-monitor/SKILL.md) | ci-cd | pipeline-ops | CronCreate-based Jenkins build monitoring (4-min polls, 60-min timeout) |

---

## Skill Metadata Fields

Each `SKILL.md` frontmatter contains:

| Field | Description |
|-------|-------------|
| `name` | Unique skill identifier (matches directory name) |
| `description` | One-line capability description used for discovery |
| `type` | Category: `quality-check`, `ci-cd`, `code-review`, `project-mgmt`, `testing`, `documentation` |
| `invoked_by` | List of agents that invoke this skill |
| `human_command` | Slash command for direct human invocation (where applicable) |

---

## Adding a New Skill

1. Create `.claude/skills/{skill-name}/SKILL.md` with frontmatter including `type` and `invoked_by`
2. Add a row to the Registry table above
3. Add a `## Skills` section to each agent that will invoke the new skill
4. Reference the skill in the agent's relevant Responsibilities section
