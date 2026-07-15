# Claude Configuration Setup

This directory contains configuration for Claude AI agents and MCP (Model Context Protocol) servers used in the EdgeFabric Atlas project.

## Quick Setup

### 1. Configure MCP Servers (Jenkins, Jira, Confluence, SonarQube)

```powershell
# Copy the environment template
Copy-Item .claude\.env.example .claude\.env

# Edit .claude\.env and fill in your credentials:
# - JENKINS_USERNAME, JENKINS_API_TOKEN
# - JIRA_USERNAME, JIRA_API_TOKEN
# - CONFLUENCE_USERNAME, CONFLUENCE_API_TOKEN
# - SONAR_TOKEN
```

**Note:** These use `node --env-file` and are configured in the root `.mcp.json`.

### 2. Configure GitLab and Azure MCP Servers

```powershell
# Copy the settings template
Copy-Item .claude\settings.example.json .claude\settings.json

# Edit .claude\settings.json and fill in:
# - GITLAB_PERSONAL_ACCESS_TOKEN
# - AZURE_TENANT_ID, AZURE_CLIENT_ID, AZURE_CLIENT_SECRET
```

**Note:** These use `npx` and are configured in `.claude/settings.json`.

### 3. Update File Paths in `.mcp.json`

Edit the root `.mcp.json` and replace `C:/Users/JagannathNayak/...` with your actual workspace path:

```json
{
  "mcpServers": {
    "jenkins": {
      "args": [
        "--env-file=.claude/.env",
        "C:/Users/YourUsername/path/to/edgefabric/.claude/mcp-servers/jenkins-mcp.mjs"
      ]
    }
    // ... update all four MCP server paths
  }
}
```

## Files Overview

| File | Purpose | Safe to Commit? |
|------|---------|----------------|
| `.env.example` | Template for MCP server credentials | ✅ Yes |
| `.env` | Your actual credentials | ❌ No (gitignored) |
| `settings.example.json` | Template for GitLab/Azure config | ✅ Yes |
| `settings.json` | Your actual GitLab/Azure config | ❌ No (gitignored) |
| `settings.local.json` | Local overrides (optional) | ❌ No (gitignored) |

## Getting Tokens

### Jenkins API Token
1. Log in to https://jenkinshyd.epam.com/jenkins
2. Click your name (top right) → Configure
3. API Token section → Add new Token

### Jira API Token
1. Log in to https://jiraeu.epam.com
2. Profile → Personal Access Tokens → Create token

### Confluence API Token
1. Log in to https://kb.epam.com
2. Profile → Personal Access Tokens → Create token

### SonarQube Token
1. Log in to https://sonarhyd.epam.com
2. My Account → Security → Generate Tokens

### GitLab Personal Access Token
1. Log in to https://githyd.epam.com
2. User Settings → Access Tokens → New token
3. Scopes: `api`, `read_repository`, `write_repository`

### Azure Service Principal
Contact your Azure admin or use:
```powershell
az ad sp create-for-rbac --name "EdgeFabric-MCP" --role Contributor --scopes /subscriptions/{subscription-id}/resourceGroups/epm-icmp
```

## Troubleshooting

- **MCP servers not loading:** Check that paths in `.mcp.json` point to your actual workspace.
- **Authentication errors:** Verify tokens haven't expired; regenerate if needed.
- **GitLab/Azure not working:** Ensure `settings.json` exists and has valid credentials.

## Security

- Never commit `.env`, `settings.json`, or `settings.local.json`
- Rotate tokens if accidentally exposed
- Use read-only tokens when possible

