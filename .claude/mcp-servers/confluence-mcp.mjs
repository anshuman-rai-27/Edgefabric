import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { z } from "zod";

const BASE_URL = process.env.CONFLUENCE_BASE_URL?.replace(/\/$/, "");
const USERNAME = process.env.CONFLUENCE_USERNAME;
const API_TOKEN = process.env.CONFLUENCE_API_TOKEN;
const DEFAULT_SPACE = process.env.CONFLUENCE_SPACE_KEY ?? "EPMICMP";
const ATLAS_PARENT_ID = process.env.CONFLUENCE_PARENT_ID ?? "2744702484";

if (!BASE_URL || !USERNAME || !API_TOKEN) {
  process.stderr.write("Missing required env vars: CONFLUENCE_BASE_URL, CONFLUENCE_USERNAME, CONFLUENCE_API_TOKEN\n");
  process.exit(1);
}

const AUTH = Buffer.from(`${USERNAME}:${API_TOKEN}`).toString("base64");

async function confluenceGet(path) {
  const url = `${BASE_URL}/${path.replace(/^\//, "")}`;
  const res = await fetch(url, {
    headers: { Authorization: `Basic ${AUTH}`, Accept: "application/json" },
  });
  if (!res.ok) throw new Error(`Confluence ${res.status} ${res.statusText}: GET ${url}`);
  return res.json();
}

async function confluencePost(path, body) {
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
    throw new Error(`Confluence ${res.status} ${res.statusText}: POST ${url} — ${text}`);
  }
  return res.json();
}

async function confluencePut(path, body) {
  const url = `${BASE_URL}/${path.replace(/^\//, "")}`;
  const res = await fetch(url, {
    method: "PUT",
    headers: {
      Authorization: `Basic ${AUTH}`,
      "Content-Type": "application/json",
      Accept: "application/json",
    },
    body: JSON.stringify(body),
  });
  if (!res.ok) {
    const text = await res.text();
    throw new Error(`Confluence ${res.status} ${res.statusText}: PUT ${url} — ${text}`);
  }
  return res.json();
}

const server = new McpServer({ name: "confluence", version: "1.0.0" });

server.tool(
  "confluence_get_page",
  "Get a Confluence page by ID — returns title, space, body (storage format), version, and URL",
  {
    pageId: z.string().describe("Confluence page ID (numeric string)"),
  },
  async ({ pageId }) => {
    const data = await confluenceGet(
      `rest/api/content/${encodeURIComponent(pageId)}?expand=body.storage,version,space,ancestors`
    );
    const summary = {
      id: data.id,
      title: data.title,
      space: data.space?.key,
      version: data.version?.number,
      status: data.status,
      url: `${BASE_URL}/pages/viewpage.action?pageId=${data.id}`,
      ancestors: (data.ancestors ?? []).map((a) => ({ id: a.id, title: a.title })),
      body: data.body?.storage?.value ?? null,
    };
    return { content: [{ type: "text", text: JSON.stringify(summary, null, 2) }] };
  }
);

server.tool(
  "confluence_search_pages",
  "Search Confluence pages using CQL (Confluence Query Language)",
  {
    cql: z
      .string()
      .describe(
        `CQL query string. Examples: "space = ${DEFAULT_SPACE} AND title ~ \"EPMICMPAT-42\"", "ancestor = ${ATLAS_PARENT_ID} AND title ~ \"Sprint\""`
      ),
    limit: z.number().int().positive().optional().describe("Max results to return (default: 10)"),
  },
  async ({ cql, limit }) => {
    const params = new URLSearchParams({
      cql,
      limit: String(limit ?? 10),
      expand: "version,space",
    });
    const data = await confluenceGet(`rest/api/content/search?${params}`);
    const results = (data.results ?? []).map((p) => ({
      id: p.id,
      title: p.title,
      space: p.space?.key,
      version: p.version?.number,
      url: `${BASE_URL}/pages/viewpage.action?pageId=${p.id}`,
    }));
    return {
      content: [
        {
          type: "text",
          text: JSON.stringify({ total: data.totalSize ?? results.length, results }, null, 2),
        },
      ],
    };
  }
);

server.tool(
  "confluence_create_page",
  "Create a new Confluence page under a parent page. Defaults to ATLAS parent page in EPMICMP space.",
  {
    title: z.string().describe("Page title (e.g. 'EPMICMPAT-42: LRU Eviction - Implementation')"),
    body: z.string().describe("Page content in Confluence storage format (XHTML-like markup)"),
    parentId: z
      .string()
      .optional()
      .describe(`Parent page ID (default: ${ATLAS_PARENT_ID} — ATLAS parent in EPMICMP)`),
    spaceKey: z
      .string()
      .optional()
      .describe(`Confluence space key (default: ${DEFAULT_SPACE})`),
  },
  async ({ title, body, parentId, spaceKey }) => {
    const payload = {
      type: "page",
      title,
      space: { key: spaceKey ?? DEFAULT_SPACE },
      ancestors: [{ id: parentId ?? ATLAS_PARENT_ID }],
      body: {
        storage: {
          value: body,
          representation: "storage",
        },
      },
    };
    const data = await confluencePost("rest/api/content", payload);
    return {
      content: [
        {
          type: "text",
          text: JSON.stringify(
            {
              id: data.id,
              title: data.title,
              url: `${BASE_URL}/pages/viewpage.action?pageId=${data.id}`,
              version: data.version?.number,
            },
            null,
            2
          ),
        },
      ],
    };
  }
);

server.tool(
  "confluence_update_page",
  "Update an existing Confluence page (replaces body content, increments version)",
  {
    pageId: z.string().describe("Confluence page ID to update"),
    title: z.string().describe("New page title (must be provided even if unchanged)"),
    body: z.string().describe("New page content in Confluence storage format"),
    versionNumber: z
      .number()
      .int()
      .positive()
      .describe("Current version number (fetch with confluence_get_page first, then +1)"),
  },
  async ({ pageId, title, body, versionNumber }) => {
    const payload = {
      type: "page",
      title,
      version: { number: versionNumber },
      body: {
        storage: {
          value: body,
          representation: "storage",
        },
      },
    };
    const data = await confluencePut(`rest/api/content/${encodeURIComponent(pageId)}`, payload);
    return {
      content: [
        {
          type: "text",
          text: JSON.stringify(
            {
              id: data.id,
              title: data.title,
              url: `${BASE_URL}/pages/viewpage.action?pageId=${data.id}`,
              version: data.version?.number,
            },
            null,
            2
          ),
        },
      ],
    };
  }
);

const transport = new StdioServerTransport();
await server.connect(transport);
