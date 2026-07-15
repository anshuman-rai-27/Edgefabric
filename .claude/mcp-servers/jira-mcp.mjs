import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";

const BASE_URL = process.env.JIRA_BASE_URL?.replace(/\/$/, "");
const USERNAME = process.env.JIRA_USERNAME;
const API_TOKEN = process.env.JIRA_API_TOKEN;
const DEFAULT_PROJECT = process.env.JIRA_PROJECT_KEY ?? "EPMICMPAT";

if (!BASE_URL || !USERNAME || !API_TOKEN) {
  process.stderr.write("Missing required env vars: JIRA_BASE_URL, JIRA_USERNAME, JIRA_API_TOKEN\n");
  process.exit(1);
}

const AUTH = Buffer.from(`${USERNAME}:${API_TOKEN}`).toString("base64");

// Cached field map: lowercase display name → field id (e.g. "story points" → "customfield_10016")
let fieldMap = null;

// Hardcoded fallback custom-field IDs for the EPAM Jira instance (jiraeu.epam.com).
// Used ONLY when resolveFields() returns nothing for a given name — never overrides a successful
// dynamic resolution. Multiple IDs per name allow graceful degradation across Jira instances.
// Maintained alongside Phase 2 of EPMICMPAT-236 (Copilot CLI compatibility).
const KNOWN_FIELD_IDS = {
  "story points":         ["customfield_10004", "customfield_10016"],
  "story point estimate": ["customfield_10004", "customfield_10016"],
  "story point":          ["customfield_10004", "customfield_10016"],
  "acceptance criteria":  ["customfield_12700"],
  "acceptance criterion": ["customfield_12700"],
  "ac":                   ["customfield_12700"],
  "sprint":               ["customfield_11200", "customfield_10020"],
  "sprints":              ["customfield_11200", "customfield_10020"],
};

async function jiraGet(path) {
  const url = `${BASE_URL}/${path.replace(/^\//, "")}`;
  const res = await fetch(url, {
    headers: { Authorization: `Basic ${AUTH}`, Accept: "application/json" },
  });
  if (!res.ok) throw new Error(`Jira ${res.status} ${res.statusText}: GET ${url}`);
  return res.json();
}

async function jiraPost(path, body) {
  const url = `${BASE_URL}/${path.replace(/^\//, "")}`;
  const res = await fetch(url, {
    method: "POST",
    headers: {
      Authorization: `Basic ${AUTH}`,
      "Content-Type": "application/json",
      Accept: "application/json",
    },
    body: JSON.stringify(body),
  });
  if (!res.ok) {
    const text = await res.text();
    throw new Error(`Jira ${res.status} ${res.statusText}: POST ${url} — ${text}`);
  }
  const ct = res.headers.get("content-type") || "";
  return ct.includes("application/json") ? res.json() : { status: res.status };
}

// Fetches /rest/api/2/field once and builds a lowercase-name → id map
async function resolveFields() {
  if (fieldMap) return fieldMap;
  try {
    const fields = await jiraGet("rest/api/2/field");
    fieldMap = {};
    for (const field of fields) {
      fieldMap[field.name.toLowerCase()] = field.id;
    }
    process.stderr.write(`[jira-mcp] Resolved ${Object.keys(fieldMap).length} Jira fields\n`);
  } catch (e) {
    process.stderr.write(
      `[jira-mcp] Failed to resolve field map: ${e.message}. ` +
      `Falling back to KNOWN_FIELD_IDS for story points / acceptance criteria / sprint.\n`
    );
    fieldMap = {};
  }
  return fieldMap;
}

// Returns the first non-null value from fields using a prioritised list of display name variants.
// Tries the dynamic fieldMap first, then falls back to KNOWN_FIELD_IDS for resilience when
// resolveFields() failed or returned an unexpected display name (Phase 2 of EPMICMPAT-236).
function pickField(fields, ...nameVariants) {
  // Pass 1 — dynamic resolution (preserves original behavior)
  for (const name of nameVariants) {
    const id = fieldMap?.[name.toLowerCase()];
    if (id != null && fields[id] != null) return fields[id];
  }
  // Pass 2 — hardcoded fallback (only activates when Pass 1 found nothing)
  for (const name of nameVariants) {
    const ids = KNOWN_FIELD_IDS[name.toLowerCase()] ?? [];
    for (const id of ids) {
      if (fields[id] != null) return fields[id];
    }
  }
  return null;
}

// Returns the resolved field id for the first matching name variant, or null.
// Tries the dynamic fieldMap first, then KNOWN_FIELD_IDS as fallback.
function fieldId(...nameVariants) {
  // Pass 1 — dynamic resolution
  for (const name of nameVariants) {
    const id = fieldMap?.[name.toLowerCase()];
    if (id) return id;
  }
  // Pass 2 — hardcoded fallback
  for (const name of nameVariants) {
    const ids = KNOWN_FIELD_IDS[name.toLowerCase()] ?? [];
    if (ids.length > 0) return ids[0];
  }
  return null;
}

const server = new McpServer({ name: "jira", version: "1.0.0" });

server.tool(
  "jira_get_issue",
  "Get full details of a Jira issue: title, description, acceptance criteria, subtasks, status, priority, story points, links",
  {
    issueKey: z.string().describe("Jira issue key (e.g. EPMICMPAT-42)"),
  },
  async ({ issueKey }) => {
    await resolveFields();
    const data = await jiraGet(
      `rest/api/2/issue/${encodeURIComponent(issueKey)}?expand=names,renderedFields&fields=*all`
    );
    const f = data.fields ?? {};

    // Sprint: Jira Cloud returns objects; Jira Server returns strings like "...{name=Sprint 8,...}"
    const sprintFieldId = fieldId("sprint", "sprints");
    const sprintRaw = sprintFieldId ? f[sprintFieldId] : null;
    const parseSprintValue = (v) => {
      if (!v) return null;
      if (typeof v === "string") { const m = v.match(/\bname=([^,}]+)/); return m ? m[1] : v; }
      return v.name ?? null;
    };
    const sprintName = Array.isArray(sprintRaw)
      ? parseSprintValue(sprintRaw[0])
      : parseSprintValue(sprintRaw);

    const summary = {
      key: data.key,
      summary: f.summary,
      status: f.status?.name,
      statusCategory: f.status?.statusCategory?.name,
      priority: f.priority?.name,
      storyPoints: pickField(f, "story points", "story point estimate", "story point"),
      assignee: f.assignee?.displayName ?? f.assignee?.emailAddress ?? null,
      reporter: f.reporter?.displayName ?? null,
      description: f.description,
      acceptanceCriteria: pickField(f, "acceptance criteria", "acceptance criterion", "ac"),
      subtasks: (f.subtasks ?? []).map((s) => ({
        key: s.key,
        summary: s.fields?.summary,
        status: s.fields?.status?.name,
      })),
      linkedIssues: (f.issuelinks ?? []).map((l) => ({
        type: l.type?.name,
        inward: l.inwardIssue ? `${l.inwardIssue.key}: ${l.inwardIssue.fields?.summary}` : null,
        outward: l.outwardIssue ? `${l.outwardIssue.key}: ${l.outwardIssue.fields?.summary}` : null,
      })),
      labels: f.labels ?? [],
      fixVersions: (f.fixVersions ?? []).map((v) => v.name),
      sprint: sprintName,
      created: f.created,
      updated: f.updated,
    };
    return { content: [{ type: "text", text: JSON.stringify(summary, null, 2) }] };
  }
);

server.tool(
  "jira_search_issues",
  "Search Jira issues using JQL. Use assignee = currentUser() for your stories.",
  {
    jql: z
      .string()
      .describe(
        `JQL query string. Examples: "project = ${DEFAULT_PROJECT} AND assignee = currentUser() AND statusCategory != Done ORDER BY priority ASC"`
      ),
    maxResults: z.number().int().positive().optional().describe("Max results to return (default: 20)"),
    fields: z
      .string()
      .optional()
      .describe("Comma-separated field names to include (default: summary,status,priority,assignee,story_points)"),
  },
  async ({ jql, maxResults, fields }) => {
    await resolveFields();
    const spId = fieldId("story points", "story point estimate", "story point");
    const defaultFields = ["summary", "status", "priority", "assignee", "subtasks", "labels", spId]
      .filter(Boolean)
      .join(",");

    const params = new URLSearchParams({
      jql,
      maxResults: String(maxResults ?? 20),
      fields: fields ?? defaultFields,
    });
    const data = await jiraGet(`rest/api/2/search?${params}`);
    const issues = (data.issues ?? []).map((i) => ({
      key: i.key,
      summary: i.fields?.summary,
      status: i.fields?.status?.name,
      statusCategory: i.fields?.status?.statusCategory?.name,
      priority: i.fields?.priority?.name,
      assignee: i.fields?.assignee?.displayName ?? i.fields?.assignee?.emailAddress ?? null,
      storyPoints: spId ? (i.fields?.[spId] ?? null) : null,
      subtaskCount: (i.fields?.subtasks ?? []).length,
    }));
    return {
      content: [
        {
          type: "text",
          text: JSON.stringify({ total: data.total, returned: issues.length, issues }, null, 2),
        },
      ],
    };
  }
);

server.tool(
  "jira_get_transitions",
  "Get the list of available status transitions for a Jira issue",
  {
    issueKey: z.string().describe("Jira issue key (e.g. EPMICMPAT-42)"),
  },
  async ({ issueKey }) => {
    const data = await jiraGet(`rest/api/2/issue/${encodeURIComponent(issueKey)}/transitions`);
    const transitions = (data.transitions ?? []).map((t) => ({
      id: t.id,
      name: t.name,
      to: t.to?.name,
      toCategory: t.to?.statusCategory?.name,
    }));
    return { content: [{ type: "text", text: JSON.stringify(transitions, null, 2) }] };
  }
);

server.tool(
  "jira_transition_issue",
  "Transition a Jira issue to a new status (e.g. In Progress, In Review, Done)",
  {
    issueKey: z.string().describe("Jira issue key (e.g. EPMICMPAT-42)"),
    transitionId: z.string().describe("Transition ID from jira_get_transitions"),
  },
  async ({ issueKey, transitionId }) => {
    await jiraPost(`rest/api/2/issue/${encodeURIComponent(issueKey)}/transitions`, {
      transition: { id: transitionId },
    });
    const updated = await jiraGet(`rest/api/2/issue/${encodeURIComponent(issueKey)}?fields=status`);
    return {
      content: [
        {
          type: "text",
          text: `Transitioned ${issueKey} → ${updated.fields?.status?.name}`,
        },
      ],
    };
  }
);

server.tool(
  "jira_add_comment",
  "Add a comment to a Jira issue",
  {
    issueKey: z.string().describe("Jira issue key (e.g. EPMICMPAT-42)"),
    body: z.string().describe("Comment text (plain text or Jira wiki markup)"),
  },
  async ({ issueKey, body }) => {
    const data = await jiraPost(`rest/api/2/issue/${encodeURIComponent(issueKey)}/comment`, { body });
    return {
      content: [
        {
          type: "text",
          text: `Comment added to ${issueKey} (ID: ${data.id}). Author: ${data.author?.displayName}`,
        },
      ],
    };
  }
);

server.tool(
  "jira_create_issue",
  "Create a new Jira issue (Story, Sub-task, Bug, Task, etc.) in the project",
  {
    summary: z.string().describe("Issue title / summary"),
    issueType: z.string().describe('Issue type name: "Story", "Sub-task", "Bug", "Task", "Epic"'),
    description: z.string().optional().describe("Issue description (plain text or Jira wiki markup)"),
    priority: z.string().optional().describe('Priority: "Highest", "High", "Medium", "Low", "Lowest"'),
    storyPoints: z.number().optional().describe("Story points / story size estimate"),
    parentKey: z.string().optional().describe("Parent issue key — required when issueType is Sub-task"),
    labels: z.array(z.string()).optional().describe("Labels to apply"),
    assigneeAccountId: z.string().optional().describe("Jira account ID of the assignee"),
  },
  async ({ summary, issueType, description, priority, storyPoints, parentKey, labels, assigneeAccountId }) => {
    await resolveFields();
    const fields = {
      project: { key: DEFAULT_PROJECT },
      summary,
      issuetype: { name: issueType },
    };
    if (description) fields.description = description;
    if (priority) fields.priority = { name: priority };
    if (storyPoints != null) {
      const spId = fieldId("story points", "story point estimate", "story point");
      if (spId) fields[spId] = storyPoints;
    }
    if (parentKey) fields.parent = { key: parentKey };
    if (labels?.length) fields.labels = labels;
    if (assigneeAccountId) fields.assignee = { accountId: assigneeAccountId };

    const data = await jiraPost("rest/api/2/issue", { fields });
    return {
      content: [
        {
          type: "text",
          text: JSON.stringify({ key: data.key, id: data.id, self: data.self }, null, 2),
        },
      ],
    };
  }
);

server.tool(
  "jira_add_to_sprint",
  "Add one or more Jira issues to a sprint by sprint ID",
  {
    sprintId: z.number().describe("Numeric sprint ID (get from Agile board API)"),
    issueKeys: z.array(z.string()).describe("Array of issue keys to add, e.g. [\"EPMICMPAT-42\"]"),
  },
  async ({ sprintId, issueKeys }) => {
    await jiraPost(`rest/agile/1.0/sprint/${sprintId}/issue`, { issues: issueKeys });
    return {
      content: [
        {
          type: "text",
          text: `Added ${issueKeys.join(", ")} to sprint ${sprintId}`,
        },
      ],
    };
  }
);

const transport = new StdioServerTransport();
await server.connect(transport);
