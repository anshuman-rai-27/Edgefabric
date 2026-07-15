FROM python:3.12-slim-bookworm

WORKDIR /app

# Install curl (healthcheck) + Docker CLI (container stop/start/restart tools) + Azure CLI (VM management tools)
RUN apt-get update && apt-get install -y --no-install-recommends \
        curl ca-certificates lsb-release gnupg docker.io \
    && curl -sLS https://packages.microsoft.com/keys/microsoft.asc \
        | gpg --dearmor -o /etc/apt/keyrings/microsoft.gpg \
    && AZ_DIST=$(lsb_release -cs) \
    && echo "deb [arch=amd64 signed-by=/etc/apt/keyrings/microsoft.gpg] \
        https://packages.microsoft.com/repos/azure-cli/ $AZ_DIST main" \
        > /etc/apt/sources.list.d/azure-cli.list \
    && apt-get update && apt-get install -y --no-install-recommends azure-cli \
    && rm -rf /var/lib/apt/lists/*

# Install Python dependencies
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# Copy server code
COPY server.py .

# Expose MCP Act port — INTERNAL NETWORK ONLY, do not publish to host
EXPOSE 8300

HEALTHCHECK --interval=15s --timeout=5s --retries=3 --start-period=20s \
  CMD curl -sf --max-time 3 -o /dev/null -w "%{http_code}" http://localhost:8300/ | grep -qE "^(200|404)$" || exit 1

# Docker socket is bind-mounted at runtime (docker-compose.yml or -v flag)
CMD ["python", "server.py"]

