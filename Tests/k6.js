import http from 'k6/http';
import { check, sleep } from 'k6';

// 🔥 Test configuration
export const options = {
    scenarios: {
        load_test: {
            executor: 'ramping-vus',
            startVUs: 0,
            stages: [
                { duration: '20s', target: 20 },   // ramp up
                { duration: '30s', target: 50 },   // steady load
                { duration: '60s', target: 100 },  // peak load (extended for better signal)
                { duration: '10s', target: 0 },    // ramp down
            ],
        },
    },

    thresholds: {
        http_req_duration: [
            { threshold: 'p(95)<200', abortOnFail: false },   // 95% of requests < 200ms
            { threshold: 'p(99)<400', abortOnFail: false },   // 99% of requests < 400ms
        ],
        http_req_failed: ['rate<0.01'], // <1% failures
    },
};

const BASE_URL = 'http://localhost:8080';

const params = {
    headers: {
        'Content-Type': 'application/json',
        'X-Expiration': '60000',
    },
    tags: { name: 'PUT /cache/:key' },   // group all PUT URLs under one metric name
};

const getParams = {
    tags: { name: 'GET /cache/:key' },   // group all GET URLs under one metric name
};

// ✅ Setup: verify service is reachable before load begins
export function setup() {
    const res = http.get(`${BASE_URL}/actuator/health`);
    if (res.status !== 200) {
        throw new Error(`Health check failed — service not ready (status: ${res.status}). Aborting test.`);
    }
    console.log('✅ Health check passed. Starting load test...');
}

export default function () {

    // 🔹 Dynamic key (avoid overwriting same key)
    const key = `myKey-${__VU}-${__ITER}`;

    // 🔸 Payload generated per request — unique value & timestamp each time
    const payload = JSON.stringify({
        name: "test-user",
        value: Math.random(),
        timestamp: Date.now(),
        active: true,
        region: "india",
        version: 1
    });

    // 🔸 PUT request
    let putRes = http.put(
        `${BASE_URL}/cache/client1/space1/${key}`,
        payload,
        params
    );

    const putOk = check(putRes, {
        'PUT status is 200/201': (r) => r.status === 200 || r.status === 201,
    });
    if (!putOk) {
        console.error(`PUT failed [VU=${__VU} ITER=${__ITER}]: status=${putRes.status} body=${putRes.body}`);
    }

    // 🔸 GET request
    let getRes = http.get(
        `${BASE_URL}/cache/client1/space1/${key}`,
        getParams
    );

    const getOk = check(getRes, {
        'GET status is 200': (r) => r.status === 200,
    });
    if (!getOk) {
        console.error(`GET failed [VU=${__VU} ITER=${__ITER}]: status=${getRes.status} body=${getRes.body}`);
    }

    // 🔸 Randomized think time (300ms–1.3s) — simulates real user variance
    sleep(Math.random() * 1 + 0.3);
}