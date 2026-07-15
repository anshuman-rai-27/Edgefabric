import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";

const BASE_URL = process.env.JENKINS_BASE_URL?.replace(/\/$/, "");
const USERNAME = process.env.JENKINS_USERNAME;
const API_TOKEN = process.env.JENKINS_API_TOKEN;
const PIPELINE_PATH = process.env.JENKINS_PIPELINE_PATH?.replace(/^\/|\/$/g, "");

if (!BASE_URL || !USERNAME || !API_TOKEN || !PIPELINE_PATH) {
  process.stderr.write("Missing required env vars: JENKINS_BASE_URL, JENKINS_USERNAME, JENKINS_API_TOKEN, JENKINS_PIPELINE_PATH\n");
  process.exit(1);
}

const AUTH = Buffer.from(`${USERNAME}:${API_TOKEN}`).toString("base64");

async function jenkinsGet(path) {
  const url = `${BASE_URL}/${path.replace(/^\//, "")}`;
  const res = await fetch(url, {
    headers: { Authorization: `Basic ${AUTH}`, Accept: "application/json" },
  });
  if (!res.ok) throw new Error(`Jenkins ${res.status} ${res.statusText}: GET ${url}`);
  const ct = res.headers.get("content-type") || "";
  return ct.includes("application/json") ? res.json() : res.text();
}

async function getCrumb() {
  const data = await jenkinsGet("crumbIssuer/api/json");
  return { field: data.crumbRequestField, value: data.crumb };
}

async function jenkinsPost(path) {
  const url = `${BASE_URL}/${path.replace(/^\//, "")}`;
  const crumb = await getCrumb();
  const res = await fetch(url, {
    method: "POST",
    headers: {
      Authorization: `Basic ${AUTH}`,
      [crumb.field]: crumb.value,
      "Content-Type": "application/x-www-form-urlencoded",
    },
    body: "",
  });
  return res.status;
}

const server = new McpServer({ name: "jenkins", version: "1.0.0" });

server.tool(
  "jenkins_list_branches",
  "List all branch jobs in the multibranch pipeline with their last build status",
  {},
  async () => {
    const data = await jenkinsGet(
      `${PIPELINE_PATH}/api/json?tree=jobs[name,color,url,lastBuild[number,result,timestamp]]`
    );
    return { content: [{ type: "text", text: JSON.stringify(data.jobs ?? data, null, 2) }] };
  }
);

server.tool(
  "jenkins_get_branch_status",
  "Get current status and build history for a specific branch",
  {
    branch: z.string().describe(
      "Branch job segment as Jenkins uses in URL. Use %252F for slashes (e.g. feature%252Fmy-feature). Use 'develop' for the develop branch."
    ),
  },
  async ({ branch }) => {
    const tree =
      "lastBuild[number,url,result,timestamp,duration,building]," +
      "lastCompletedBuild[number,url,result]," +
      "lastFailedBuild[number,url,result]," +
      "nextBuildNumber,color,inQueue";
    const data = await jenkinsGet(`${PIPELINE_PATH}/job/${branch}/api/json?tree=${encodeURIComponent(tree)}`);
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

server.tool(
  "jenkins_get_build_info",
  "Get detailed information about a specific build number for a branch",
  {
    branch: z.string().describe("Branch job segment (use %252F for slashes)"),
    buildNumber: z.number().int().positive().describe("Build number (e.g. 42)"),
  },
  async ({ branch, buildNumber }) => {
    const data = await jenkinsGet(`${PIPELINE_PATH}/job/${branch}/${buildNumber}/api/json`);
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

server.tool(
  "jenkins_get_console_log",
  "Get the full console output text for a specific build",
  {
    branch: z.string().describe("Branch job segment (use %252F for slashes)"),
    buildNumber: z.number().int().positive().describe("Build number"),
  },
  async ({ branch, buildNumber }) => {
    const text = await jenkinsGet(`${PIPELINE_PATH}/job/${branch}/${buildNumber}/consoleText`);
    return { content: [{ type: "text", text: typeof text === "string" ? text : JSON.stringify(text) }] };
  }
);

server.tool(
  "jenkins_trigger_build",
  "Trigger a new build for a branch (automatically handles CSRF crumb)",
  {
    branch: z.string().describe("Branch job segment (use %252F for slashes)"),
  },
  async ({ branch }) => {
    const status = await jenkinsPost(`${PIPELINE_PATH}/job/${branch}/build`);
    const msg =
      status === 201 ? "Build queued successfully (201 Created)" :
      status === 200 ? "Build triggered (200 OK)" :
      status === 302 ? "Build triggered, redirect received (302)" :
      `Unexpected status: ${status}`;
    return { content: [{ type: "text", text: msg }] };
  }
);

server.tool(
  "jenkins_get_queue_info",
  "Get all currently queued builds across the Jenkins instance",
  {},
  async () => {
    const data = await jenkinsGet("queue/api/json");
    return { content: [{ type: "text", text: JSON.stringify(data, null, 2) }] };
  }
);

const transport = new StdioServerTransport();
await server.connect(transport);
