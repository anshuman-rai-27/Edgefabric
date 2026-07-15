# RebalanceVM NSG Rules - All Rules Needed

## Summary
RebalanceVM is in the same NSG (AtlasEdgeFabricNSG) as LoadBalancerVMs. You need to add NSG rules to allow inbound/outbound traffic.

---

## Required NSG Rules to Add

### Rule 1: Allow Inbound on Port 8085 (CRITICAL)
```
Name:                Allow-RebalanceService-8085
Direction:           Inbound
Protocol:            TCP
Source Port Range:   * (Any)
Destination Port Range: 8085  ← THE PORT RANGE HERE
Source:              Any
Destination:         Any
Action:              Allow
Priority:            200
```

**Execute with:**
```powershell
az network nsg rule create `
  --resource-group epm-icmp `
  --nsg-name AtlasEdgeFabricNSG `
  --name Allow-RebalanceService-8085 `
  --priority 200 `
  --direction Inbound `
  --access Allow `
  --protocol Tcp `
  --source-address-prefixes VirtualNetwork `
  --destination-port-ranges 8085
```

### Rule 2: Allow Outbound to Service Registry Port 8090 (REQUIRED)
```
Name:                Allow-SR-8090-Outbound
Direction:           Outbound
Protocol:            TCP
Source Port Range:   * (Any)
Destination Port Range: 8090  ← THE PORT RANGE HERE (SR listens on 8090)
Source:              VirtualNetwork
Destination:         SR-IP/32 (or SR subnet CIDR)
Action:              Allow
Priority:            201
```

**Execute with:**
```powershell
$SR_IP = (az vm show -g epm-icmp -n ServiceRegistryVM --show-details --query privateIps -o tsv)

az network nsg rule create `
  --resource-group epm-icmp `
  --nsg-name AtlasEdgeFabricNSG `
  --name Allow-SR-8090-Outbound `
  --priority 201 `
  --direction Outbound `
  --access Allow `
  --protocol Tcp `
  --source-address-prefixes VirtualNetwork `
  --destination-address-prefixes "$SR_IP/32" `
  --destination-port-ranges 8090
```

### Rule 3: Allow Outbound to MQTT Port 1883 (REQUIRED)
```
Name:                Allow-MQTT-1883-Outbound
Direction:           Outbound
Protocol:            TCP
Source Port Range:   * (Any)
Destination Port Range: 1883  ← THE PORT RANGE HERE (MQTT listens on 1883)
Source:              VirtualNetwork
Destination:         SR-IP/32 (MQTT runs on SR)
Action:              Allow
Priority:            202
```

**Execute with:**
```powershell
$SR_IP = (az vm show -g epm-icmp -n ServiceRegistryVM --show-details --query privateIps -o tsv)

az network nsg rule create `
  --resource-group epm-icmp `
  --nsg-name AtlasEdgeFabricNSG `
  --name Allow-MQTT-1883-Outbound `
  --priority 202 `
  --direction Outbound `
  --access Allow `
  --protocol Tcp `
  --source-address-prefixes VirtualNetwork `
  --destination-address-prefixes "$SR_IP/32" `
  --destination-port-ranges 1883
```

### Rule 4: Allow Outbound to Cache Nodes Ports 8081-8083 (REQUIRED)
```
Name:                Allow-CacheNodes-8081-8083-Outbound
Direction:           Outbound
Protocol:            TCP
Source Port Range:   * (Any)
Destination Port Range: 8081-8083  ← THE PORT RANGE HERE (Cache nodes listen on these)
Source:              VirtualNetwork
Destination:         Cache Node IPs/32 (all 3 cache nodes)
Action:              Allow
Priority:            203
```

**Execute with:**
```powershell
$CN1_IP = (az vm show -g epm-icmp -n CacheNodeVM1 --show-details --query privateIps -o tsv)
$CN2_IP = (az vm show -g epm-icmp -n CacheNodeVM2 --show-details --query privateIps -o tsv)
$CN3_IP = (az vm show -g epm-icmp -n CacheNodeVM3 --show-details --query privateIps -o tsv)

az network nsg rule create `
  --resource-group epm-icmp `
  --nsg-name AtlasEdgeFabricNSG `
  --name Allow-CacheNodes-8081-8083-Outbound `
  --priority 203 `
  --direction Outbound `
  --access Allow `
  --protocol Tcp `
  --source-address-prefixes VirtualNetwork `
  --destination-address-prefixes "$CN1_IP/32" "$CN2_IP/32" "$CN3_IP/32" `
  --destination-port-ranges 8081-8083
```

### Rule 5: Allow Outbound DNS Port 53 (RECOMMENDED)
```
Name:                Allow-DNS-53-Outbound
Direction:           Outbound
Protocol:            UDP
Source Port Range:   * (Any)
Destination Port Range: 53  ← THE PORT RANGE HERE (DNS listens on port 53)
Source:              VirtualNetwork
Destination:         AzureDNS
Action:              Allow
Priority:            204
```

**Execute with:**
```powershell
az network nsg rule create `
  --resource-group epm-icmp `
  --nsg-name AtlasEdgeFabricNSG `
  --name Allow-DNS-53-Outbound `
  --priority 204 `
  --direction Outbound `
  --access Allow `
  --protocol Udp `
  --source-address-prefixes VirtualNetwork `
  --destination-address-prefixes AzureDNS `
  --destination-port-ranges 53
```

---

## Azure Portal GUI Instructions (If Using Portal Instead of CLI)

When adding rules in Azure Portal, use these settings:

**For Inbound Rule (8085):**
1. Direction: **Inbound**
2. Source: Click dropdown → Select **Service Tag** → Select **VirtualNetwork**
3. Destination: **Any** (or keep as *)
4. Protocol: **TCP**
5. Port: **8085**
6. Action: **Allow**
7. Priority: **200**

**For Outbound Rules (8090, 1883, 8081-8083, 53):**
1. Direction: **Outbound**
2. Source: Click dropdown → Select **Service Tag** → Select **VirtualNetwork**
3. Destination: For specific IPs, select **IP Addresses** → enter the IP (e.g., SR-IP/32). For AzureDNS, select **Service Tag** → select **AzureDNS**
4. Protocol: **TCP** (or UDP for DNS)
5. Port: 8090, 1883, 8081-8083, or 53 respectively
6. Action: **Allow**
7. Priority: 201, 202, 203, 204 respectively

**Note:** In the portal dropdown, "VirtualNetwork" is under **Service Tag** option, not in the first "Any" dropdown.

---

## All Rules Summary Table

| Rule Name | Direction | Protocol | Port | Source | Destination | Priority | Required |
|-----------|-----------|----------|------|--------|-------------|----------|----------|
| Allow-RebalanceService-8085 | Inbound | TCP | 8085 | VirtualNetwork | Any | 200 | ✅ YES |
| Allow-SR-8090-Outbound | Outbound | TCP | 8090 | VirtualNetwork | SR-IP/32 | 201 | ✅ YES |
| Allow-MQTT-1883-Outbound | Outbound | TCP | 1883 | VirtualNetwork | SR-IP/32 | 202 | ✅ YES |
| Allow-CacheNodes-8081-8083-Outbound | Outbound | TCP | 8081-8083 | VirtualNetwork | Cache-IPs/32 | 203 | ✅ YES |
| Allow-DNS-53-Outbound | Outbound | UDP | 53 | VirtualNetwork | AzureDNS | 204 | ✅ YES |

---

## Important: Port Range Clarification

**PORT RANGE = DESTINATION PORT (where traffic is going TO)**

In NSG rules:
- **Source Port Range**: Usually `*` (Any) - the originating port on the source VM (not restricted)
- **Destination Port Range**: The specific port on the destination service (what you want to allow)

Examples:
- Allow-RebalanceService-8085: RebalanceVM **listens on 8085**, so destination port = **8085**
- Allow-SR-8090-Outbound: Service Registry **listens on 8090**, so destination port = **8090**
- Allow-MQTT-1883-Outbound: MQTT broker **listens on 1883**, so destination port = **1883**
- Allow-CacheNodes-8081-8083-Outbound: Cache nodes **listen on 8081-8083**, so destination ports = **8081-8083**
- Allow-DNS-53-Outbound: Azure DNS **listens on 53**, so destination port = **53**

The port numbers in these rules are always **DESTINATION ports** (where the service listens).

---

## Why These Rules

- **Inbound 8085**: Rebalance service listens on port 8085 (HTTP API, metrics, health checks)
- **Outbound 8090**: Register with Service Registry and fetch node topology
- **Outbound 1883**: Subscribe to MQTT node events (MQTT broker on SR)
- **Outbound 8081-8083**: Perform data migration and rebalancing operations on cache nodes
- **Outbound 53**: DNS resolution for internal hostnames

---

## Verification

After adding rules, verify they exist:

```powershell
az network nsg rule list -g epm-icmp --nsg-name AtlasEdgeFabricNSG -o table
```

Should show all 5 rules with correct ports and directions.

---

## Next Steps

1. Execute all 5 az commands above (or copy them into a PowerShell script)
2. Wait 2-3 minutes for Azure to propagate the rules
3. Trigger Jenkins deployment on main/release-v4 branch
4. Verify rebalance health: `curl http://localhost:8085/actuator/health` (should return UP)

Done!








