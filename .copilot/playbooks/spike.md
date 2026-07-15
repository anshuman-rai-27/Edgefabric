# Playbook: spike

> Research and investigation only — no code changes, produces knowledge

**Complexity:** `varies`
**Stages:** 6
**Agents involved:** analyst, architect, reviewer, scout

## Stage IDs (execution order)

```
  requirements
  human_gate_1
  deep_research
  architecture_analysis
  human_gate_2
  kb_publish
```

## How the Orchestrator Uses This Playbook

The orchestrator agent in Copilot CLI reads the embedded YAML below and executes it stage by stage:

1. Resolve runtime placeholders (`{state_dir}`, `{issue_id}`, etc.) from the user request and session context.
2. For each stage, dispatch to the named `agent` with the resolved `prompt`.
3. Honor `inputs`/`outputs` contracts - downstream stages consume artifacts from `state_dir`.
4. Apply `sprint_update` to transition the Jira ticket between stages.
5. Stop on first failure unless the stage declares `continue_on_failure: true`.

## Workflow Definition (source of truth)

```yaml
name: spike
description: Research and investigation only — no code changes, produces knowledge
complexity: varies

triggers:
  - pipeline_type: spike
  - explicit_command: "/plan spike"

stages:
  - id: requirements
    agent: analyst
    description: "Understand what needs to be researched"
    inputs: [user_input]
    outputs: [requirement.json]
    prompt: |
      You are the Analyst agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      SPIKE MODE. No Jira transition needed unless ticket exists.

      1. Understand what needs to be researched and why.
      2. Define 3–5 specific research questions that will have concrete answers.
      3. Identify scope boundaries (what is IN scope, what is OUT).

      Write your complete output as JSON to {state_dir}/requirement.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/requirement.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/requirement.json. SUMMARY: [research questions count + scope]."

  - id: human_gate_1
    type: human_approval
    description: "Confirm research questions and scope"
    show: [requirement.json]
    gate_display: |
      Story:             {issue_id} — {title}
      Workflow:          spike (research only — no code output)
      Research questions:
        1. {question}
        2. {question}
        ...
      Constraints:       bullet list
    ask_prompt: "Research scope for {issue_id} shown above. Proceed with investigation?"
    ask_options: ["Proceed", "Refine scope"]

  - id: deep_research
    agent: scout
    description: "Deep codebase exploration for research questions"
    inputs: [requirement.json]
    outputs: [context_maps/]
    prompt: |
      You are the Scout agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read requirement.json from {state_dir}/requirement.json.

      Answer each research question from requirement.json:research_questions.
      Max 5 queries. Max 10 files per invocation.

      Write one exploration file per research question to {state_dir}/context_maps/ using Bash (e.g., cat <<'EOF' > file).

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/context_maps/ files.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/context_maps/. SUMMARY: [questions answered count + key finding]."

  - id: architecture_analysis
    agent: architect
    description: "Analyze findings, produce options and recommendations"
    inputs: [requirement.json, context_maps/]
    outputs: [architecture.json]
    prompt: |
      You are the Architect agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Read:
      - requirement.json from {state_dir}/requirement.json
      - context_maps/ from {state_dir}/context_maps/

      SPIKE MODE — produce options, do NOT draft ADRs yet (exploration only).

      1. Synthesize Scout findings into coherent analysis.
      2. For each research question: summarize findings, evaluate options, give recommendation.
      3. Identify risks and unknowns that remain.
      4. Do NOT draft ADRs yet — this is exploration only.

      Write your complete output as JSON to {state_dir}/architecture.json using the Write tool.

      ## OUTPUT RULES
      - All detailed output goes in {state_dir}/architecture.json.
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. OUTPUT: {state_dir}/architecture.json. SUMMARY: [options evaluated + top recommendation]."

  - id: human_gate_2
    type: human_approval
    description: "Review research findings and recommendations"
    show: [architecture.json, context_maps/]
    gate_display: |
      Research questions answered: N
      Top recommendation: {one sentence from architecture.json}
      Options evaluated:
        Q1: {question} → recommended: {option}
        Q2: {question} → recommended: {option}
        ...
      Remaining unknowns: bullet list of risks/unknowns
    ask_prompt: "Research findings for {issue_id} shown above. Approve KB publishing?"
    ask_options: ["Approve", "Cancel"]

  - id: kb_publish
    agent: reviewer
    action: publish_to_kb
    description: "Publish research findings to KB"
    inputs: [architecture.json, requirement.json, context_maps/]
    sprint_update: "Done"
    prompt: |
      You are the Reviewer agent for EPM-ICMP EdgeFabric Atlas.
      State directory: {state_dir}

      Publish spike findings to KB.
      Confluence space: EPMICMP, parent: 2744702484.
      Publish as: spike_findings. Tag with story ID and date.

      Read: {state_dir}/architecture.json, {state_dir}/requirement.json, {state_dir}/context_maps/.
      Update Jira to "Done" if ticket exists.

      ## OUTPUT RULES
      - Your text response must be ≤3 sentences.
      - Format: "STATUS: [pass/fail]. SUMMARY: [KB page URL + Jira status]."
```

---

> **Note (EPMICMPAT-236):** This playbook is the GitHub Copilot CLI variant of `.claude/agents/workflows/spike.yaml`. The original YAML is the source of truth - when stages or prompts change, edit `.claude/agents/workflows/spike.yaml` first, then re-run `scripts/convert-workflows-to-playbooks.ps1`. The orchestrator agent (`.copilot/agents/` once Phase 6 lands) parses the embedded YAML block at runtime.
