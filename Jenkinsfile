pipeline {
    agent { label 'linux' }

    tools {
        jdk 'JDK-21'
        maven 'Maven 3.9.8'
    }

    environment {
        MVN_REPO = "${WORKSPACE}/.m2repo"
        SONAR_TOKEN = credentials('JenkinsAtlasToken')
        AZURE_CRED_ID = 'azure-edgefabric-sp'
        ACR_NAME = 'EdgeFabricCR'
        ACR_LOGIN = 'edgefabriccr-a4hpcvfvbmbxdhce.azurecr.io'
        RESOURCE_GROUP = 'epm-icmp'
        LB_VM_NAME_1 = 'LoadBalancerVM1'
        LB_VM_NAME_2 = 'LoadBalancerVM2'
        AZURE_LB_IP = '52.140.53.197'
        CACHE_VM_NAME_1 = 'CacheNodeVM1'
        CACHE_VM_NAME_2 = 'CacheNodeVM2'
        CACHE_VM_NAME_3 = 'CacheNodeVM3'
        SR_VM_NAME = 'ServiceRegistryVM'
        // REBALANCE_VM_NAME removed — rebalance coordinator embedded in load-balancer-service (Phase 2)
        MONITORING_VM_NAME = 'MonitoringVM'
        AGENTIC_OPS_VM_NAME = 'AgenticOpsVM'
        MQTT_PORT = '1883'
        CACHE_PORT = '8081'
        SWIM_PORT = '9081'
    }

    stages {

        stage('Checkout') {
            steps {
                deleteDir()
                checkout scm
            }
        }

        stage('Build & Test') {
            steps {
                sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" -N clean install'
                dir('hashing-core') {
                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" clean install'
                }
                dir('consistent-hashing-core') {
                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" clean install'
                }
                // edgefabric-core removed (Phase 2) — inlined into load-balancer-service
                dir('service-registry') {
                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" clean test'
                }
                dir('load-balancer-service') {
                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" clean test'
                }
                // rebalance-service removed (Phase 2) — coordinator merged into load-balancer-service

                script {
                    parallel(
                            cache_node: {
                                dir('cache-node-service') {
                                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" clean test'
                                }
                            },
                            mcp_act: {
                                dir('mcp-act') {
                                    sh 'python3 -m py_compile server.py test_actions.py'
                                }
                            },
                            mcp_observe: {
                                dir('mcp-observe') {
                                    sh 'python3 -m py_compile server.py test_server.py'
                                }
                            },
                            ops_agent: {
                                dir('ops-agent') {
                                    sh 'python3 -m compileall .'
                                }
                            }
                    )
                }
            }
            post {
                always {
                    dir('cache-node-service') {
                        junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml'
                    }
                    dir('load-balancer-service') {
                        junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml'
                    }
                    dir('service-registry') {
                        junit allowEmptyResults: true, testResults: 'target/surefire-reports/*.xml'
                    }
                    // rebalance-service removed (Phase 2)
                }
            }
        }

        stage('SonarQube Analysis') {
            steps {
                script {
                    def ws = env.WORKSPACE
                    def sonarJavaBinaries = [
                            "${ws}/hashing-core/target/classes",
                            "${ws}/consistent-hashing-core/target/classes",
                            "${ws}/service-registry/target/classes",
                            "${ws}/load-balancer-service/target/classes",
                            "${ws}/cache-node-service/target/classes"
                    ].join(',')
                    def sonarJavaTestBinaries = [
                            "${ws}/hashing-core/target/test-classes",
                            "${ws}/consistent-hashing-core/target/test-classes",
                            "${ws}/service-registry/target/test-classes",
                            "${ws}/load-balancer-service/target/test-classes",
                            "${ws}/cache-node-service/target/test-classes"
                    ].join(',')

                    sh 'find . -name "report-task.txt" -delete || true'
                    withSonarQubeEnv('SonarHyd') {
                        sh """
              mvn -B sonar:sonar \
                -Dsonar.java.binaries=${sonarJavaBinaries} \
                -Dsonar.java.test.binaries=${sonarJavaTestBinaries} \
                -Dsonar.projectKey=EPM-ICMP-ATLAS \
                -Dsonar.login=$SONAR_TOKEN
            """
                    }
                }
            }
        }

        stage('Quality Gate') {
            steps {
                timeout(time: 70, unit: 'MINUTES') {
                    waitForQualityGate abortPipeline: true
                }
            }
        }

        stage('Package') {
            steps {
                script {
                    parallel(
                            cache_node: {
                                dir('cache-node-service') {
                                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" -DskipTests package'
                                }
                            },
                            load_balancer: {
                                dir('load-balancer-service') {
                                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" -DskipTests package'
                                }
                            },
                            service_registry: {
                                dir('service-registry') {
                                    sh 'mvn -B -Dmaven.repo.local="$MVN_REPO" -DskipTests package'
                                }
                            },
                            // rebalance: removed (Phase 2) — coordinator embedded in load-balancer-service
                            mcp_act: {
                                dir('mcp-act') {
                                    sh 'python3 -m py_compile server.py test_actions.py'
                                }
                            },
                            mcp_observe: {
                                dir('mcp-observe') {
                                    sh 'python3 -m py_compile server.py test_server.py'
                                }
                            },
                            ops_agent: {
                                dir('ops-agent') {
                                    sh 'python3 -m compileall .'
                                }
                            }
                    )
                }
            }
            post {
                success {
                    dir('cache-node-service') {
                        archiveArtifacts artifacts: 'target/**/*.jar', allowEmptyArchive: true
                    }
                    dir('load-balancer-service') {
                        archiveArtifacts artifacts: 'target/**/*.jar', allowEmptyArchive: true
                    }
                    dir('service-registry') {
                        archiveArtifacts artifacts: 'target/**/*.jar', allowEmptyArchive: true
                    }
                    // rebalance-service removed (Phase 2)
                    dir('mcp-act') {
                        archiveArtifacts artifacts: 'target/**/*.jar', allowEmptyArchive: true
                    }
                    dir('mcp-observe') {
                        archiveArtifacts artifacts: 'target/**/*.jar', allowEmptyArchive: true
                    }
                    dir('ops-agent') {
                        archiveArtifacts artifacts: 'target/**/*.jar', allowEmptyArchive: true
                    }
                }
            }
        }

        stage('Build & Push to ACR') {
            when {
                anyOf {
                    branch 'main'
                    branch pattern: 'release-*', comparator: 'GLOB'
                }
            }
            steps {
                withCredentials([azureServicePrincipal(
                        credentialsId: env.AZURE_CRED_ID,
                        subscriptionIdVariable: 'AZ_SUB',
                        clientIdVariable: 'AZ_CLIENT',
                        clientSecretVariable: 'AZ_SECRET',
                        tenantIdVariable: 'AZ_TENANT'
                )]) {
                    script {
                        sh 'az login --service-principal -u $AZ_CLIENT -p $AZ_SECRET --tenant $AZ_TENANT'
                        sh 'az account set --subscription $AZ_SUB'
                        sh "az acr login --name ${ACR_NAME}"

                        def tag = "${env.BRANCH_NAME}-${env.BUILD_NUMBER}"
                        env.DOCKER_IMAGE_TAG = tag

                        echo "Building & pushing ACR images with tag: ${tag}"

                        parallel(
                                service_registry: {
                                    dir('service-registry') {
                                        sh """
                    docker build -t ${ACR_LOGIN}/service-registry:${tag} .
                    docker push ${ACR_LOGIN}/service-registry:${tag}
                  """
                                    }
                                },
                                cache_node: {
                                    dir('cache-node-service') {
                                        sh """
                    docker build -t ${ACR_LOGIN}/cache-node-service:${tag} .
                    docker push ${ACR_LOGIN}/cache-node-service:${tag}
                  """
                                    }
                                },
                                load_balancer: {
                                    dir('load-balancer-service') {
                                        sh """
                    docker build -t ${ACR_LOGIN}/load-balancer-service:${tag} .
                    docker push ${ACR_LOGIN}/load-balancer-service:${tag}
                  """
                                    }
                                },
                                // rebalance-service removed (Phase 2) — coordinator embedded in load-balancer-service
                                mcp_act: {
                                    dir('mcp-act') {
                                        sh """
                    docker build -t ${ACR_LOGIN}/mcp-act:${tag} .
                    docker push ${ACR_LOGIN}/mcp-act:${tag}
                  """
                                    }
                                },
                                mcp_observe: {
                                    dir('mcp-observe') {
                                        sh """
                    docker build -t ${ACR_LOGIN}/mcp-observe:${tag} .
                    docker push ${ACR_LOGIN}/mcp-observe:${tag}
                  """
                                    }
                                },
                                ops_agent: {
                                    dir('ops-agent') {
                                        sh """
                    docker build -t ${ACR_LOGIN}/ops-agent:${tag} .
                    docker push ${ACR_LOGIN}/ops-agent:${tag}
                  """
                                    }
                                }
                        )
                    }
                }
            }
        }

        // ---------------------------------------------------------------
        //  DEPLOY TO AZURE VMs
        //  Required order:  MQTT → SR → LB (×2) → Cache Nodes (×3)
        //  LB runs on 2 VMs behind Azure Load Balancer (rebalance coordinator embedded)
        //  Cache nodes run on 3 separate VMs
        //  RebalancingVM ELIMINATED (Phase 2) — coordinator merged into LB
        // ---------------------------------------------------------------
        stage('Deploy to Azure VMs') {
            when {
                anyOf {
                    branch 'main'
                    branch pattern: 'release-*', comparator: 'GLOB'
                }
            }
            steps {
                withCredentials([azureServicePrincipal(
                        credentialsId: env.AZURE_CRED_ID,
                        subscriptionIdVariable: 'AZ_SUB',
                        clientIdVariable: 'AZ_CLIENT',
                        clientSecretVariable: 'AZ_SECRET',
                        tenantIdVariable: 'AZ_TENANT'
                )]) {

                    script {

                        def tag = env.DOCKER_IMAGE_TAG

                        sh """
                    az login --service-principal -u "\$AZ_CLIENT" -p "\$AZ_SECRET" --tenant "\$AZ_TENANT"
                    az account set --subscription "\$AZ_SUB"
                """

                        def srPrivateIp = sh(script: "az vm show -g ${RESOURCE_GROUP} -n ${SR_VM_NAME} --show-details --query privateIps -o tsv", returnStdout: true).trim()
                        def lbIp1      = sh(script: "az vm show -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_1} --show-details --query privateIps -o tsv", returnStdout: true).trim()
                        def lbIp2      = sh(script: "az vm show -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_2} --show-details --query privateIps -o tsv", returnStdout: true).trim()
                        def cacheIp1   = sh(script: "az vm show -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_1} --show-details --query privateIps -o tsv", returnStdout: true).trim()
                        def cacheIp2   = sh(script: "az vm show -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_2} --show-details --query privateIps -o tsv", returnStdout: true).trim()
                        def cacheIp3   = sh(script: "az vm show -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_3} --show-details --query privateIps -o tsv", returnStdout: true).trim()
                        // rebalanceIp removed — RebalancingVM eliminated (Phase 2)

                        echo "VM IPs:"
                        echo "SR: ${srPrivateIp}"
                        echo "LB1: ${lbIp1}"
                        echo "LB2: ${lbIp2}"
                        echo "CN1: ${cacheIp1}"
                        echo "CN2: ${cacheIp2}"
                        echo "CN3: ${cacheIp3}"
                        // Rebalance coordinator is embedded in LB — no separate VM

                        // -----------------------------
                        // STEP 1 — Deploy MQTT + SR
                        // -----------------------------

                        echo "----- STEP 1: Deploying MQTT + Service Registry -----"

                        // Install Docker on SR VM
                        sh """
                    az vm run-command invoke -g ${RESOURCE_GROUP} -n ${SR_VM_NAME} --command-id RunShellScript --scripts '
                        if ! command -v docker >/dev/null; then
                            apt-get update -y
                            apt-get install -y docker.io
                            systemctl enable docker
                            systemctl start docker
                        fi
                    '
                """

                        // Start MQTT + Service Registry
                        sh """
                    az vm run-command invoke -g ${RESOURCE_GROUP} -n ${SR_VM_NAME} --command-id RunShellScript --scripts '
                        set -e

                        docker network create sr-net 2>/dev/null || true

                        echo "Starting Mosquitto MQTT broker..."
                        docker stop mosquitto || true
                        docker rm mosquitto || true
                        docker run -d --name mosquitto --network sr-net --restart unless-stopped \
                            -p ${MQTT_PORT}:1883 \
                            eclipse-mosquitto:2 mosquitto -c /mosquitto-no-auth.conf

                        echo "Waiting for Mosquitto..."
                        sleep 5

                        echo "${AZ_SECRET}" | docker login ${ACR_LOGIN} -u "${AZ_CLIENT}" --password-stdin
                        docker pull ${ACR_LOGIN}/service-registry:${tag}

                        echo "Deploying Service Registry..."
                        docker stop service-registry || true
                        docker rm service-registry || true

                        docker run -d --name service-registry --network sr-net --restart unless-stopped \
                            -p 8090:8090 \
                            -e MQTT_BROKER_URL=tcp://mosquitto:1883 \
                            ${ACR_LOGIN}/service-registry:${tag}

                        echo "Waiting for SR local health..."
                        for i in \$(seq 1 20); do
                            if curl -sf http://localhost:8090/actuator/health >/dev/null 2>&1; then
                                echo "Service Registry is healthy locally."
                                exit 0
                            fi
                            echo "Waiting for SR health check..."
                            sleep 3
                        done

                        echo "ERROR: SR failed to become healthy." >&2
                        exit 1
                    '
                """
                        // -----------------------------
                        // STEP 1.5 — Check SR reachability from ALL 3 cache VMs
                        // -----------------------------

                        echo "----- STEP 1.5: Confirming SR reachability from cache VMs -----"

                        for (vm in [CACHE_VM_NAME_1, CACHE_VM_NAME_2, CACHE_VM_NAME_3]) {
                            // REBALANCE_VM_NAME removed — RebalancingVM eliminated (Phase 2)
                            sh """
                        az vm run-command invoke -g ${RESOURCE_GROUP} -n ${vm} --command-id RunShellScript --scripts '
                            echo "Checking SR reachability from VM: ${vm}"

                            for i in \$(seq 1 20); do
                                if curl -sf http://${srPrivateIp}:8090/actuator/health >/dev/null 2>&1; then
                                    echo "SR reachable from ${vm}"
                                    exit 0
                                fi

                                echo "Waiting for SR from ${vm}... attempt \$i"
                                sleep 3
                            done

                            echo "ERROR: SR NOT reachable from ${vm}" >&2
                            exit 1
                        '
                    """
                        }

                        // -----------------------------
                        // STEP 1.6 — Install Docker on all VMs (parallel)
                        // -----------------------------

                        echo "----- STEP 1.6: Installing Docker on all VMs -----"

                        def dockerInstallScript = '''
                    if ! command -v docker >/dev/null; then
                        echo "Installing Docker..."
                        apt-get update -y
                        apt-get install -y docker.io
                        systemctl enable docker
                        systemctl start docker
                        echo "Docker installed."
                    else
                        echo "Docker already installed."
                    fi
                '''

                        parallel(
                                lb1_docker: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_1} --command-id RunShellScript --scripts '${dockerInstallScript}'"
                                },
                                lb2_docker: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_2} --command-id RunShellScript --scripts '${dockerInstallScript}'"
                                },
                                cn1_docker: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_1} --command-id RunShellScript --scripts '${dockerInstallScript}'"
                                },
                                cn2_docker: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_2} --command-id RunShellScript --scripts '${dockerInstallScript}'"
                                },
                                cn3_docker: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_3} --command-id RunShellScript --scripts '${dockerInstallScript}'"
                                },
                                 rebalance_docker: {
                                     // REBALANCE_VM_NAME removed — RebalancingVM eliminated (Phase 2)
                                     echo "RebalancingVM step skipped — rebalance coordinator embedded in load-balancer-service"
                                 }
                        )

                        // -----------------------------
                        // STEP 2 — Deploy Load Balancers
                        // -----------------------------

                        echo "----- STEP 2: Deploying Load Balancers -----"

                        def deployLB = { vmName ->
                            return """
                        az vm run-command invoke -g ${RESOURCE_GROUP} -n ${vmName} --command-id RunShellScript --scripts '
                            set -e
                            echo "Deploying Load Balancer on ${vmName}..."

                            echo "${AZ_SECRET}" | docker login ${ACR_LOGIN} -u "${AZ_CLIENT}" --password-stdin

                            docker pull ${ACR_LOGIN}/load-balancer-service:${tag}
                            docker stop load-balancer || true
                            docker rm load-balancer || true

                            docker run -d --name load-balancer --restart unless-stopped \
                                -p 8080:8080 \
                                -e SERVICE_REGISTRY_URL=http://${srPrivateIp}:8090 \
                                -e MQTT_BROKER_URL=tcp://${srPrivateIp}:${MQTT_PORT} \
                                ${ACR_LOGIN}/load-balancer-service:${tag}

                            echo "Checking LB health on ${vmName}..."
                            for i in \$(seq 1 20); do
                                if curl -sf http://localhost:8080/actuator/health >/dev/null 2>&1; then
                                    echo "Load Balancer on ${vmName} is healthy."
                                    exit 0
                                fi
                                sleep 3
                            done

                            echo "ERROR: Load Balancer on ${vmName} failed health check." >&2
                            exit 1
                        '
                    """
                        }

                        parallel(
                                lb1: { sh deployLB(LB_VM_NAME_1) },
                                lb2: { sh deployLB(LB_VM_NAME_2) }
                        )

                        // -----------------------------
                        // STEP 2.5 — Rebalance Service REMOVED (Phase 2)
                        // Rebalance coordinator is now embedded inside load-balancer-service.
                        // No separate container, no RebalancingVM — coordinator starts with LB on port 8080.
                        // -----------------------------


                        // -----------------------------
                        // STEP 2.6 — Deploy Monitoring Stack to MONITORING_VM_NAME
                        // -----------------------------

                        echo "----- STEP 2.6: Deploying Monitoring Stack on ${MONITORING_VM_NAME} -----"

                        sh """
                    az vm run-command invoke -g ${RESOURCE_GROUP} -n ${MONITORING_VM_NAME} --command-id RunShellScript --scripts '
                        set -e

                        mkdir -p /opt/monitoring
                        cat > /opt/monitoring/prometheus.yml <<'EOF'
global:
  scrape_interval: 15s

scrape_configs:
  - job_name: 'spring-services'
    metrics_path: '/actuator/prometheus'
    static_configs:
      - targets: ["${lbIp1}:8080","${lbIp2}:8080","${srPrivateIp}:8090","${cacheIp1}:8081","${cacheIp2}:8082","${cacheIp3}:8083"]
        # rebalanceIp:8085 removed — coordinator embedded in LB (Phase 2)
EOF

                        docker network create monitoring-net 2>/dev/null || true

                        # Loki
                        docker stop loki || true; docker rm loki || true
                        docker run -d --name loki --network monitoring-net --restart unless-stopped -p 3100:3100 grafana/loki:2.8.2

                        # Prometheus
                        docker stop prometheus || true; docker rm prometheus || true
                        docker run -d --name prometheus --network monitoring-net --restart unless-stopped -p 9090:9090 -v /opt/monitoring/prometheus.yml:/etc/prometheus/prometheus.yml prom/prometheus

                        # Grafana
                        docker stop grafana || true; docker rm grafana || true
                        docker run -d --name grafana --network monitoring-net --restart unless-stopped -p 3000:3000 grafana/grafana
'
"""

                        // -----------------------------
                        // STEP 2.7 — Deploy Promtail to all VMs (monitor logs)
                        // -----------------------------

                        echo "----- STEP 2.7: Deploying Promtail to all VMs -----"

                        def promtailCfg = '''server:
  http_listen_port: 9080
positions:
  filename: /tmp/positions.yaml
clients:
  - url: http://${monitoringIp}:3100/loki/api/v1/push
scrape_configs:
  - job_name: docker
    static_configs:
      - targets: [localhost]
        labels:
          job: docker
          __path__: /var/lib/docker/containers/*/*.log
'''

                        // Deploy promtail to key VMs in parallel
                        parallel (
                                // promtail_rebalance removed — RebalancingVM eliminated (Phase 2)
                                promtail_sr: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${SR_VM_NAME} --command-id RunShellScript --scripts 'cat > /opt/promtail.yml <<\'EOF\'\n${promtailCfg}\nEOF; docker run -d --name promtail --network host -v /var/lib/docker/containers:/var/lib/docker/containers:ro -v /opt/promtail.yml:/etc/promtail/promtail-config.yml grafana/promtail:2.10.0 -config.file=/etc/promtail/promtail-config.yml'"
                                },
                                promtail_monitoring: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${MONITORING_VM_NAME} --command-id RunShellScript --scripts 'cat > /opt/promtail.yml <<\'EOF\'\n${promtailCfg}\nEOF; docker run -d --name promtail --network host -v /var/lib/docker/containers:/var/lib/docker/containers:ro -v /opt/promtail.yml:/etc/promtail/promtail-config.yml grafana/promtail:2.10.0 -config.file=/etc/promtail/promtail-config.yml'"
                                },
                                promtail_ops: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${AGENTIC_OPS_VM_NAME} --command-id RunShellScript --scripts 'cat > /opt/promtail.yml <<\'EOF\'\n${promtailCfg}\nEOF; docker run -d --name promtail --network host -v /var/lib/docker/containers:/var/lib/docker/containers:ro -v /opt/promtail.yml:/etc/promtail/promtail-config.yml grafana/promtail:2.10.0 -config.file=/etc/promtail/promtail-config.yml'"
                                }
                        )

                        // -----------------------------
                        // STEP 2.8 — Deploy Ops Components to AGENTIC_OPS_VM_NAME
                        // -----------------------------

                        echo "----- STEP 2.8: Deploying Ops Components on ${AGENTIC_OPS_VM_NAME} -----"

                        sh """
                    az vm run-command invoke -g ${RESOURCE_GROUP} -n ${AGENTIC_OPS_VM_NAME} --command-id RunShellScript --scripts '
                        set -e
                        echo "${AZ_SECRET}" | docker login ${ACR_LOGIN} -u "${AZ_CLIENT}" --password-stdin

                        docker pull ${ACR_LOGIN}/mcp-act:${tag} || true
                        docker stop mcp-act || true; docker rm mcp-act || true
                        docker run -d --name mcp-act --restart unless-stopped -e SERVICE_REGISTRY_URL=http://${srPrivateIp}:8090 -e MQTT_BROKER_URL=tcp://${srPrivateIp}:${MQTT_PORT} ${ACR_LOGIN}/mcp-act:${tag} || true

                        docker pull ${ACR_LOGIN}/mcp-observe:${tag} || true
                        docker stop mcp-observe || true; docker rm mcp-observe || true
                        docker run -d --name mcp-observe --restart unless-stopped -e SERVICE_REGISTRY_URL=http://${srPrivateIp}:8090 -e MQTT_BROKER_URL=tcp://${srPrivateIp}:${MQTT_PORT} ${ACR_LOGIN}/mcp-observe:${tag} || true

                        docker pull ${ACR_LOGIN}/ops-agent:${tag} || true
                        docker stop ops-agent || true; docker rm ops-agent || true
                        docker run -d --name ops-agent --restart unless-stopped -e SERVICE_REGISTRY_URL=http://${srPrivateIp}:8090 -e MQTT_BROKER_URL=tcp://${srPrivateIp}:${MQTT_PORT} ${ACR_LOGIN}/ops-agent:${tag} || true
                    '
"""

                        // STEP 3 — Deploy Cache Nodes
                        // -----------------------------

                        echo "----- STEP 3: Deploy Cache Nodes -----"

                        def deployCacheNode = { vmName, nodeId, nodeIp ->
                            return """
                        az vm run-command invoke -g ${RESOURCE_GROUP} -n ${vmName} --command-id RunShellScript --scripts '
                            set -e
                            echo "Deploying Cache Node ${nodeId} on ${vmName}..."

                            echo "${AZ_SECRET}" | docker login ${ACR_LOGIN} -u "${AZ_CLIENT}" --password-stdin
                            docker pull ${ACR_LOGIN}/cache-node-service:${tag}

                            docker stop cache-node || true
                            docker rm cache-node || true

                            docker run -d --name cache-node --network host --restart unless-stopped \
                                -e SWIM_NODE_ID=${nodeId} \
                                -e SWIM_ADVERTISE_ADDRESS=${nodeIp} \
                                -e SWIM_SWIM_PORT=${SWIM_PORT} \
                                -e SWIM_HTTP_PORT=${CACHE_PORT} \
                                -e SWIM_SEED_NODES_0=http://${cacheIp1}:${CACHE_PORT} \
                                -e REGISTRY_URL=http://${srPrivateIp}:8090/registry/nodes \
                                -e NODE_HOST=${nodeIp} \
                                -e NODE_PORT=${CACHE_PORT} \
                                ${ACR_LOGIN}/cache-node-service:${tag}

                            echo "Waiting for Cache Node ${nodeId} health..."
                            for i in \$(seq 1 20); do
                                if curl -sf http://localhost:${CACHE_PORT}/actuator/health >/dev/null 2>&1; then
                                    echo "Cache Node ${nodeId} is healthy."
                                    exit 0
                                fi
                                sleep 3
                            done

                            echo "ERROR: Cache Node ${nodeId} failed health check." >&2
                            exit 1
                        '
                    """
                        }

                        // 3.1 Seed Node first
                        echo "--- Deploying SEED Node (node-1) on ${CACHE_VM_NAME_1} ---"
                        sh deployCacheNode(CACHE_VM_NAME_1, "node-1", cacheIp1)

                        // Wait for seed to fully come up
                        echo "Waiting 20 seconds for seed node to stabilize..."
                        sleep 20

                        // 3.2 Deploy node-2 and node-3 in parallel
                        echo "--- Deploying node-2 and node-3 (parallel) ---"
                        parallel(
                                cn2: { sh deployCacheNode(CACHE_VM_NAME_2, "node-2", cacheIp2) },
                                cn3: { sh deployCacheNode(CACHE_VM_NAME_3, "node-3", cacheIp3) }
                        )


                        // -----------------------------
                        // STEP 4 — Verify Registration (5‑minute timeout)
                        // -----------------------------

                        echo "----- STEP 4: Waiting for SR to show all 3 nodes -----"

                        sh """
                    az vm run-command invoke -g ${RESOURCE_GROUP} -n ${SR_VM_NAME} --command-id RunShellScript --scripts '
                        echo "Checking Service Registry for registered nodes..."

                        for i in \$(seq 1 60); do   # 60 attempts × 5 sec = 5 minutes
                            COUNT=\$(curl -sf http://localhost:8090/registry/nodes/registered-nodes \
                                | python3 -c "import sys,json; print(len(json.load(sys.stdin)))" 2>/dev/null || echo 0)

                            echo "Registered nodes: \$COUNT"

                            if [ "\$COUNT" -ge 3 ]; then
                                echo "All 3 Cache Nodes registered successfully!"
                                exit 0
                            fi

                            sleep 5
                        done

                        echo "ERROR: Only \$COUNT nodes registered within 5 minutes." >&2
                        exit 1
                    '
                """


                        // -----------------------------
                        // STEP 5 — Verify health (LB + CN)
                        // -----------------------------

                        echo "----- STEP 5: Health Checks on All VMs -----"

                        parallel(

                                lb1_health: {
                                    sh """
                            az vm run-command invoke -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_1} --command-id RunShellScript --scripts '
                                echo "Checking LB1 health..."
                                curl -sf http://localhost:8080/actuator/health || exit 1
                                echo "LB1 is healthy."
                            '
                        """
                                },

                                lb2_health: {
                                    sh """
                            az vm run-command invoke -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_2} --command-id RunShellScript --scripts '
                                echo "Checking LB2 health..."
                                curl -sf http://localhost:8080/actuator/health || exit 1
                                echo "LB2 is healthy."
                            '
                        """
                                },

                                cn1_health: {
                                    sh """
                            az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_1} --command-id RunShellScript --scripts '
                                echo "Checking Cache Node 1 health..."
                                curl -sf http://localhost:${CACHE_PORT}/actuator/health || exit 1
                                echo "Cache Node 1 is healthy."
                            '
                        """
                                },

                                cn2_health: {
                                    sh """
                            az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_2} --command-id RunShellScript --scripts '
                                echo "Checking Cache Node 2 health..."
                                curl -sf http://localhost:${CACHE_PORT}/actuator/health || exit 1
                                echo "Cache Node 2 is healthy."
                            '
                        """
                                },

                                cn3_health: {
                                    sh """
                            az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_3} --command-id RunShellScript --scripts '
                                echo "Checking Cache Node 3 health..."
                                curl -sf http://localhost:${CACHE_PORT}/actuator/health || exit 1
                                echo "Cache Node 3 is healthy."
                            '
                        """
                                },

                                // rebalance_health removed — RebalancingVM eliminated (Phase 2)
                                // Rebalance coordinator is embedded in load-balancer health check (port 8080)
                                rebalance_health: {
                                    echo "RebalancingVM health check skipped — coordinator embedded in LB (Phase 2)"
                                }
                        )


                        // -----------------------------
                        // STEP 6 — Docker cleanup on all VMs
                        // -----------------------------

                        echo "----- STEP 6: Docker Cleanup on All Nodes -----"

                        def cleanupScript = '''
                    echo "Cleaning up unused Docker images..."
                    docker image prune -a -f
                '''

                        parallel(
                                sr_cleanup: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${SR_VM_NAME} --command-id RunShellScript --scripts '${cleanupScript}'"
                                },
                                lb1_cleanup: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_1} --command-id RunShellScript --scripts '${cleanupScript}'"
                                },
                                lb2_cleanup: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${LB_VM_NAME_2} --command-id RunShellScript --scripts '${cleanupScript}'"
                                },
                                cn1_cleanup: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_1} --command-id RunShellScript --scripts '${cleanupScript}'"
                                },
                                cn2_cleanup: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_2} --command-id RunShellScript --scripts '${cleanupScript}'"
                                },
                                cn3_cleanup: {
                                    sh "az vm run-command invoke -g ${RESOURCE_GROUP} -n ${CACHE_VM_NAME_3} --command-id RunShellScript --scripts '${cleanupScript}'"
                                }
                                // rebalance_cleanup removed — RebalancingVM eliminated (Phase 2)
                        )


                        echo "========================================================="
                        echo "DEPLOYMENT COMPLETED SUCCESSFULLY!"
                        echo "Service Registry: ${srPrivateIp}:8090"
                        echo "Load Balancer 1: ${lbIp1}:8080  (rebalance coordinator embedded)"
                        echo "Load Balancer 2: ${lbIp2}:8080  (rebalance coordinator embedded)"
                        echo "Cache Node 1: ${cacheIp1}:${CACHE_PORT}"
                        echo "Cache Node 2: ${cacheIp2}:${CACHE_PORT}"
                        echo "Cache Node 3: ${cacheIp3}:${CACHE_PORT}"
                        echo "RebalancingVM: ELIMINATED (Phase 2) — coordinator in LB"
                        echo "========================================================="
                    }
                }
            }
        }
    }

    post {
        success { echo "Pipeline SUCCESS for ${env.BRANCH_NAME}" }
        failure { echo "Pipeline FAILED for ${env.BRANCH_NAME}" }
        always {
            sh "docker logout ${ACR_LOGIN} || true"
        }
    }
}