# EdgeFabric Atlas — CI/CD & Azure Deployment

## Azure Infrastructure

### Resource Group
`epm-icmp` — all VMs, ACR, and networking resources live here.

### Virtual Machines

| VM Name | Role | What Runs On It | Networking |
|---|---|---|---|
| `ServiceRegistryVM` | Service Registry + MQTT broker | **Mosquitto** (container, port 1883) + **Service Registry** (container, port 8090). Both share a Docker bridge network (`sr-network`) so SR reaches broker by container name. | Private IP resolved at deploy time via `az vm show --show-details --query privateIps`. |
| `LoadBalancerVM` | Load Balancer | **Load Balancer** (container, port 8080). Connects to SR and MQTT on the SR VM's **private IP** across the VNet. | Exposes 8080. Uses SR private IP for `SERVICE_REGISTRY_URL` and `MQTT_BROKER_URL`. |
| `CacheNodeVM` | Cache cluster (all 3 nodes) | **3 cache node containers** on a **single VM** using `--network host`. Each gets a unique HTTP port (8081/8082/8083) and SWIM UDP port (9081/9082/9083). All share the VM's private IP. | Host networking — no port mapping, containers bind directly to the VM's network stack. SWIM seeds point to `${cachePrivateIp}:808x`. |
| `RebalanceVM` | Rebalance Service | **Rebalance Service** (container, port 8085). Listens to MQTT for node events and migrates data between cache nodes after topology changes. Connects to SR and MQTT on the SR VM's **private IP** across the VNet. | Private IP resolved at deploy time via `az vm show --show-details --query privateIps`. |

### VM Layout Diagram

```
Azure VNet (epm-icmp)
│
├── ServiceRegistryVM (private IP: auto-resolved)
│   ├── [mosquitto]         :1883  (Docker bridge: sr-network)
│   └── [service-registry]  :8090  (Docker bridge: sr-network)
│
├── LoadBalancerVM
│   └── [load-balancer]     :8080  (default Docker network)
│       ├── MQTT_BROKER_URL    = tcp://<SR-VM-IP>:1883
│       └── SERVICE_REGISTRY_URL = http://<SR-VM-IP>:8090
│
├── RebalanceVM
│   └── [rebalance-service]  :8085  (default Docker network)
│       ├── MQTT_BROKER_URL      = tcp://<SR-VM-IP>:1883
│       └── SERVICE_REGISTRY_URL = http://<SR-VM-IP>:8090
│
└── CacheNodeVM (private IP: auto-resolved)
    ├── [cache-node-1]  HTTP :8081  UDP :9081  (--network host)
    ├── [cache-node-2]  HTTP :8082  UDP :9082  (--network host)
    └── [cache-node-3]  HTTP :8083  UDP :9083  (--network host)
        ├── REGISTRY_URL       = http://<SR-VM-IP>:8090/registry/nodes
        ├── SWIM_ADVERTISE_ADDRESS = <CacheVM-IP>
        └── SWIM_SEED_NODES    = http://<CacheVM-IP>:8081,8082,8083
```

### Azure Container Registry (ACR)

| Setting | Value |
|---|---|
| Registry name | `EdgeFabricCR` |
| Login server | `edgefabriccr-a4hpcvfvbmbxdhce.azurecr.io` |
| Authentication | Azure Service Principal (`edgefabric_jenkins_sp`) |
| Image tag format | `{branch}-{buildNumber}` (e.g. `main-42`) |

**Images pushed:**
- `edgefabriccr-….azurecr.io/service-registry:{tag}`
- `edgefabriccr-….azurecr.io/load-balancer-service:{tag}`
- `edgefabriccr-….azurecr.io/cache-node-service:{tag}`
- `edgefabriccr-….azurecr.io/rebalance-service:{tag}`

---

## CI/CD Pipeline (Jenkinsfile)

### Pipeline Identity
- **Jenkins path**: `job/EPM-ICMP/job/EPM-ICMP-JAN2026/job/EPM-ICMP-EDGEFABRIC/job/EPM-ICMP-EFATLAS/job/EPM-ICMP-ci-test`
- **Agent**: `linux`
- **Tools**: JDK 21, Maven 3.9.8
- **Source**: GitLab @ `https://githyd.epam.com`

### Pipeline Stages

```
Checkout → Clean Maven Repo → Env Check → Build & Test → SonarQube → Quality Gate → Package → Build & Push to ACR → Deploy to Azure VMs → Smoke Tests
                                              │                                          │                              │
                                              │ (all branches)                           │ (main / release-* only)      │
                                              ▼                                          ▼                              ▼
                                         Tests run in                              Docker build +                 Ordered VM
                                         parallel (3 svc)                          parallel push                  deployment
```

### Stage Details

| Stage | What It Does | Branch Gate |
|---|---|---|
| **Checkout** | `deleteDir()` + `checkout scm` | All |
| **Clean Maven Repo** | Wipes `${WORKSPACE}/.m2repo` for clean builds | All |
| **Env Check** | Prints `java -version` and `mvn -v` | All |
| **Build & Test** | Sequential: parent POM → `hashing-core` → `consistent-hashing-core` → `edgefabric-core`. Then **parallel**: `cache-node-service`, `load-balancer-service`, `service-registry`, `rebalance-service` (`mvn clean test`). JUnit results collected per service. | All |
| **SonarQube Analysis** | `mvn sonar:sonar` with project key `EPM-ICMP-ATLAS` to `SonarHyd` server | All |
| **Quality Gate** | `waitForQualityGate abortPipeline: true` (70 min timeout) | All |
| **Package** | Parallel `mvn -DskipTests package` for all 4 services. Archives JARs. | All |
| **Build & Push to ACR** | Azure SP login → `az acr login` → parallel `docker build` + `docker push` for all 4 services. Tag: `{branch}-{buildNumber}`. | `main` or `release-*` |
| **Deploy to Azure VMs** | 3-step ordered deployment (details below) | `main` or `release-*` |
| **Smoke Tests** | Verifies SR registration, LB registered-nodes, PUT + GET via LB | `main` or `release-*` |

### Deployment Order (Critical)

The deployment follows a strict sequence matching the system's dependency chain:

```
STEP 1: ServiceRegistryVM          STEP 2: LoadBalancerVM          STEP 2.5: RebalanceVM           STEP 3: CacheNodeVM
┌─────────────────────────┐        ┌────────────────────────┐      ┌────────────────────────┐      ┌─────────────────────────┐
│ 1. Install Docker       │        │ 1. docker login ACR    │      │ 1. docker login ACR    │      │ 1. docker login ACR     │
│ 2. Create sr-network    │        │ 2. docker pull LB      │      │ 2. docker pull rebal   │      │ 2. docker pull cache    │
│ 3. Pull & start         │        │ 3. Stop old container  │      │ 3. Stop old container  │      │ 3. Stop ALL old cache   │
│    Mosquitto            │        │ 4. Start LB with:      │      │ 4. Start rebalance     │      │    containers           │
│ 4. Health-check MQTT    │───────▸│    - SR private IP     │──────▸│    with:               │──────▸│ 4. Start sequentially:  │
│ 5. docker login ACR     │        │    - MQTT broker URL   │      │    - SR private IP     │      │    node-1 → wait healthy│
│ 6. Pull & start SR      │        │ 5. Health-check LB     │      │    - MQTT broker URL   │      │    node-2 → wait healthy│
│ 7. Health-check SR      │───────▸│                        │      │ 5. Health-check (8085) │      │    node-3 → wait healthy│
│    (20 attempts, 5s)    │        │    (20 attempts, 5s)   │      │    (20 attempts, 3s)   │      │    (20 attempts, 3s ea) │
└─────────────────────────┘        └────────────────────────┘      └────────────────────────┘      │ 5. 10s SWIM convergence │
                                                                                                   └─────────────────────────┘
```

### Post-Deploy Verification
1. **SR registration check**: Polls `GET /registry/nodes/registered-nodes` on SR VM up to 30 times waiting for count ≥ 3.
2. **SWIM cluster check**: Hits `/actuator/health` on all 3 cache node ports, reports healthy count.
3. **Docker image cleanup**: Parallel `docker image prune -a -f` on all 3 VMs (removes orphaned images from previous deployments).

### Smoke Tests
Run on `main` / `release-*` after deployment:
1. `GET /registry/nodes/registered-nodes` on SR VM — verifies nodes registered.
2. `GET /cache/registered-nodes` on LB VM — verifies MQTT propagation worked (LB received node events).
3. `PUT /cache/123/cs/smokeTestKey123` with `text/plain` body via LB — quorum write.
4. `GET /cache/123/cs/smokeTestKey123` via LB — quorum read, verifies end-to-end data path.

---

## Docker Configuration

### Dockerfiles

| Service | Base Image | JVM Tuning | Exposed Ports |
|---|---|---|---|
| `service-registry` | `eclipse-temurin:21` | Defaults | 8090 |
| `load-balancer-service` | `eclipse-temurin:21` | `-Xms512m -Xmx1g -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+AlwaysPreTouch` | 8080 |
| `rebalance-service` | `eclipse-temurin:21` | `-Xms256m -Xmx512m -XX:+UseG1GC -XX:MaxGCPauseMillis=100` | 8085 |
| `cache-node-service` | `eclipse-temurin:21` | `-Xms512m -Xmx1g -XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+AlwaysPreTouch` | 8081-8084, 9081-9084 |

### Cache Node Host Networking
Cache nodes use `--network host` on Azure because:
- Each node needs a **unique UDP port** for SWIM. Docker bridge networking would require complex UDP port forwarding.
- All 3 nodes share the VM's private IP but bind to different ports.
- `SWIM_BIND_ADDRESS=0.0.0.0` + `SWIM_ADVERTISE_ADDRESS=<VM-private-IP>` ensures SWIM peers can reach each other.

### SR VM Docker Network
Mosquitto and Service Registry share a Docker bridge network (`sr-network`) so SR can connect to the MQTT broker via `tcp://mosquitto:1883` (container name resolution).

---

## Environment Variables Passed at Deploy Time

### Service Registry (on SR VM)
| Variable | Value |
|---|---|
| `MQTT_BROKER_URL` | `tcp://mosquitto:1883` (container name — same Docker network) |

### Load Balancer (on LB VM)
| Variable | Value |
|---|---|
| `MQTT_BROKER_URL` | `tcp://<SR-VM-private-IP>:1883` |
| `SERVICE_REGISTRY_URL` | `http://<SR-VM-private-IP>:8090` |

### Rebalance Service (on Rebalance VM)
| Variable | Value |
|---|---|
| `MQTT_BROKER_URL` | `tcp://<SR-VM-private-IP>:1883` |
| `SERVICE_REGISTRY_URL` | `http://<SR-VM-private-IP>:8090` |

### Cache Nodes (on Cache VM, per node)
| Variable | Example (node-1) |
|---|---|
| `SERVER_PORT` | `8081` |
| `SWIM_NODE_ID` | `node-1` |
| `SWIM_SWIM_PORT` | `9081` |
| `SWIM_HTTP_PORT` | `8081` |
| `SWIM_BIND_ADDRESS` | `0.0.0.0` |
| `SWIM_ADVERTISE_ADDRESS` | `<CacheVM-private-IP>` |
| `SWIM_SEED_NODES_0..2` | `http://<CacheVM-IP>:8081`, `…:8082`, `…:8083` |
| `REGISTRY_URL` | `http://<SR-VM-private-IP>:8090/registry/nodes` |
| `NODE_HOST` | `<CacheVM-private-IP>` |

---

## Credentials & Secrets

| Secret | Jenkins Credential ID | Usage |
|---|---|---|
| SonarQube token | `JenkinsAtlasToken` | `mvn sonar:sonar -Dsonar.login=…` |
| Azure Service Principal | `edgefabric_jenkins_sp` | `az login`, `az acr login`, `az vm run-command`, `docker login` to ACR |

The Azure SP provides: `AZ_CLIENT` (client ID), `AZ_SECRET` (client secret), `AZ_TENANT` (tenant), `AZ_SUB` (subscription).

---

## Key Design Decisions

| Decision | Rationale |
|---|---|
| 3 VMs instead of 1 | Separates concerns: SR+MQTT, LB, cache cluster, and rebalance each on their own VM for isolation |
| All cache nodes on single VM with host networking | Simplifies networking for SWIM UDP. In production, each node would be on its own VM. |
| Sequential cache node startup | Ensures SWIM seed (node-1) is healthy before node-2/3 attempt to join |
| Pull before stop | `docker pull` downloads the new image while the old container is still running, minimizing downtime |
| `docker image prune -a -f` after deploy | Prevents disk exhaustion from accumulated old images across deployments |
| `az vm run-command` for deployment | No SSH keys needed — uses Azure control plane. Trade-off: slower (~30s per command) but more secure. |
| Smoke tests via `az vm run-command` on LB VM | Tests the actual deployed environment, not a proxy. Verifies the full chain: LB → cache nodes → SR registration → MQTT propagation. |

