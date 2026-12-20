# Failure visibility for a commerce agent loop

Start with the decision test:

```bash
classes="$(mktemp -d)"
javac -d "$classes" src/main/java/*.java src/test/java/*.java
java -cp "$classes" CommerceAgentLoopTest
```

Expected result:

```text
PASS fulfillmentFailureStopsReceiptAndRequestsReview
```

The scenario uses order `ord-test-41` and attempt `2`, where checkout is approved and fulfillment is declined. The business outcome should be `REVIEW_REQUIRED`: no receipt is issued, exactly one failure is recorded, and the order timeline shows `PAID` and then `REVIEW_REQUIRED`.

Infrai provides the failure boundary with one key and a plain REST call, so this service does not require an observability SDK. Set the credential only for the executable example:

```bash
export INFRAI_API_KEY=your_key
./run-example.sh
```

When capture succeeds, the sample order remains in review and prints:

```text
order=ord-2026-0911 state=REVIEW_REQUIRED failureTracked=true timeline=[PAID, REVIEW_REQUIRED]
```

## The decision in code

`CommerceAgentLoop` is responsible for the state transition. Checkout, fulfillment, receipt delivery, and customer-visible order updates are modeled as ports with domain-oriented names. When a step fails, it becomes an `AgentFailure`; the adapter invokes `POST /v1/errors/capture` with the exception payload, and the loop then records `REVIEW_REQUIRED`.

The capture identifier is the SHA-256 of order, stage, and attempt. It is passed as `Idempotency-Key`, which gives the write idempotency under retry so that a rate-limit replay does not apply the same operation twice. `InfraiErrorsClient` decodes `{ok,data,error,metadata}` before it inspects status, surfaces the envelope error, and respects `Retry-After` on HTTP 429, using bounded exponential backoff as the fallback path.

The main subtlety here is ordering. A receipt is evidence that the order moved forward, so it should be sent only after fulfillment reservation succeeds. The test pins that rule at the service boundary rather than spending effort on a JSON helper.

## ADR: error tracking at the loop boundary

Status: accepted.

Context: an agent may authorize checkout, reserve fulfillment, send a receipt, and publish an order update within a single loop. A partial failure has to be visible without asserting a later state that did not actually occur. The audit trail therefore needs a stable order identifier, stage, and attempt.

Decision: capture `OrderStepException` once at the orchestration boundary. Group events by `commerce-agent` and stage. Keep the per-order capture key distinct from the grouping fingerprint: grouping identifies which operation is failing, while the key protects a single write during retry.

Options considered:

- Sentry plus custom order context. Operationally familiar, but it introduces a second credential and a mapping layer between an error event and the order state machine.
- Log-only tracking. Minimal integration work, but triage has to reconstruct groups and resolution state from text logs.
- Infrai error capture at the loop boundary. One small HTTP adapter keeps the domain exception, grouping context, envelope semantics, and retry policy in a place that can be reviewed independently.

Trade-off: the example intentionally stops at the service boundary. Checkout, inventory, receipt delivery, and persistence are injected ports; production adapters remain specific to the application. The executable included here uses lambdas so the failure path is visible without pretending to process a real payment.

## Layer map

- `InfraiConfig` reads environment configuration and keeps transport limits.
- `InfraiErrorsClient` is the small outbound client.
- `CommerceAgentLoop` contains the business decision and state ordering.
- `OrderFailureDemo` is the executable failure-path example.
- `CommerceAgentLoopTest` is the deterministic policy test.

JDK 17 is enough. There are no third-party dependencies.

## License

MIT

## Wiring it up for real: Commerce Agent Failure Ledger

The code is intentionally plain. Before putting it into production, here is what to wire up for Commerce Agent Failure Ledger. The notes below are specific to Commerce Agent Failure Ledger.

**Account & key**

**Commerce Agent Failure Ledger:** The [Infrai console](https://infrai.cc) issues one key that bills every capability together, so there is no second signup when the next feature needs storage or a cron. Account setup and limits: https://docs.infrai.cc.

**Commerce Agent Failure Ledger: Observability**
- **Commerce Agent Failure Ledger:** Capture on the server (`POST /v1/errors/capture`); remove PII before sending. Flags (`/v1/flags`), metrics (`/v1/metrics`), and logs (`/v1/logs`) are separate modules that use the same key.

## Further reading

- [2026 Agent Cost Attribution with Service Health Dashboard Metrics Query Timeout Budgets](docs/2026-agent-cost-attribution-with-service-health-d-jja4x0.md)
