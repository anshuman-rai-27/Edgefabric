import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";

const SONAR_URL = process.env.SONAR_URL?.replace(/\/$/, "");
const SONAR_TOKEN = process.env.SONAR_TOKEN;
const DEFAULT_PROJECT = process.env.SONAR_PROJECT_KEY;

if (!SONAR_URL || !SONAR_TOKEN || !DEFAULT_PROJECT) {
  process.stderr.write("Missing required env vars: SONAR_URL, SONAR_TOKEN, SONAR_PROJECT_KEY\n");
  process.exit(1);
}

async function sonarGet(path) {
  const url = `${SONAR_URL}/${path.replace(/^\//, "")}`;
  const res = await fetch(url, {
    headers: { Authorization: `Bearer ${SONAR_TOKEN}`, Accept: "application/json" },
  });
  if (!res.ok) throw new Error(`SonarQube ${res.status} ${res.statusText}: GET ${url}`);
  return res.json();
}

const server = new McpServer({ name: "sonarqube", version: "1.0.0" });

server.tool(
  "sonar_quality_gate",
  "Get the quality gate pass/fail status for a project",
  {
    projectKey: z.string().optional().describe(`SonarQube project key (default: ${DEFAULT_PROJECT})`),
  },
  async ({ projectKey }) => {
    const key = projectKey ?? DEFAULT_PROJECT;
    const data = await sonarGet(`api/qualitygates/project_status?projectKey=${encodeURIComponent(key)}`);
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

server.tool(
  "sonar_get_issues",
  "Search for issues (bugs, vulnerabilities, code smells) in a project",
  {
    projectKey: z.string().optional().describe(`Project key (default: ${DEFAULT_PROJECT})`),
    types: z
      .string()
      .optional()
      .describe("Comma-separated issue types: BUG,VULNERABILITY,CODE_SMELL (default: all)"),
    severities: z
      .string()
      .optional()
      .describe("Comma-separated severities: BLOCKER,CRITICAL,MAJOR,MINOR,INFO"),
    statuses: z
      .string()
      .optional()
      .describe("Comma-separated statuses: OPEN,CONFIRMED,REOPENED,RESOLVED,CLOSED"),
    page: z.number().int().positive().optional().describe("Page number (default: 1)"),
  },
  async ({ projectKey, types, severities, statuses, page }) => {
    const key = projectKey ?? DEFAULT_PROJECT;
    const params = new URLSearchParams({
      componentKeys: key,
      ps: "50",
      p: String(page ?? 1),
    });
    if (types) params.set("types", types);
    if (severities) params.set("severities", severities);
    if (statuses) params.set("statuses", statuses);
    const data = await sonarGet(`api/issues/search?${params}`);
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

server.tool(
  "sonar_get_metrics",
  "Get code quality metrics for a project (coverage, bugs, vulnerabilities, duplications, etc.)",
  {
    projectKey: z.string().optional().describe(`Project key (default: ${DEFAULT_PROJECT})`),
    metricKeys: z
      .string()
      .optional()
      .describe(
        "Comma-separated metric keys (default: coverage,duplicated_lines_density,bugs,vulnerabilities,code_smells,security_hotspots,ncloc,reliability_rating,security_rating,sqale_rating)"
      ),
  },
  async ({ projectKey, metricKeys }) => {
    const key = projectKey ?? DEFAULT_PROJECT;
    const metrics =
      metricKeys ??
      "coverage,duplicated_lines_density,bugs,vulnerabilities,code_smells,security_hotspots,ncloc,reliability_rating,security_rating,sqale_rating";
    const data = await sonarGet(
      `api/measures/component?component=${encodeURIComponent(key)}&metricKeys=${encodeURIComponent(metrics)}`
    );
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

server.tool(
  "sonar_get_hotspots",
  "Get security hotspots for a project",
  {
    projectKey: z.string().optional().describe(`Project key (default: ${DEFAULT_PROJECT})`),
    status: z.enum(["TO_REVIEW", "REVIEWED"]).optional().describe("Filter by hotspot status"),
  },
  async ({ projectKey, status }) => {
    const key = projectKey ?? DEFAULT_PROJECT;
    const params = new URLSearchParams({ projectKey: key, ps: "50" });
    if (status) params.set("status", status);
    const data = await sonarGet(`api/hotspots/search?${params}`);
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

server.tool(
  "sonar_get_project_branches",
  "List all analysis branches for a project",
  {
    projectKey: z.string().optional().describe(`Project key (default: ${DEFAULT_PROJECT})`),
  },
  async ({ projectKey }) => {
    const key = projectKey ?? DEFAULT_PROJECT;
    const data = await sonarGet(`api/project_branches/list?project=${encodeURIComponent(key)}`);
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

const transport = new StdioServerTransport();
await server.connect(transport);
