# 2026 Agent Cost Attribution with Service Health Dashboard Metrics Query Timeout Budgets

A B2B SaaS agent dashboard has competing obligations: render a small uptime chart promptly, and explain which customer operation incurred each model charge even when that operation retries. TL;DR: keep the chart on pre-aggregated health counters and gauges over small time ranges, retain individual usage records for reconciliation, and move historical aggregation out of the interactive request. Widening a metrics query until it reconstructs an entire agent run makes dashboard availability depend on accounting work. Those responsibilities need separate budgets.

An exactly-once mindset begins with the distinction between a business operation and a physical attempt. One operation may succeed once while incurring several billable attempts; a green chart cannot establish that its cost attribution is complete. Likewise, pagination is useful only when a documented contract supports it. It does not, by itself, bound the work required to aggregate a large time range.

## How should service health dashboard metrics preserve cost attribution within a query timeout budget?

Three identities matter in the proposed application design: the tenant, the logical operation, and the physical attempt. A usage record also needs its own stable identity, so redelivering an observation does not count the same attempt twice. These are application-owned fields, not assumed parameters of a metrics API. Keep them in an audit trail that can explain how a tenant total was produced, including the source observation and the aggregation revision.

Count attempts honestly.

For example, consider an illustrative operation with two attempts, one unsuccessful and one successful. Its completion count is one; its observed cost includes both attempts when both produced charge records. This is a design example, not a measured bill. An idempotency key on the business action protects the business effect, while deduplicating usage observations protects the accounting projection. Neither rule authorizes discarding the cost of a distinct attempt. Where a response is missing, leave the corresponding usage unresolved until reconciliation supplies evidence; a timeout alone proves neither that no work occurred nor that a charge occurred.

The small health view can use pre-aggregated health_check_ok, health_check_fail, and last_success_timestamp, with an explicit observation window and freshness indicator. An empty window is unknown, not proof of health. Logs belong in the subsequent drill-down, after a metric identifies the interval that needs investigation. A log severity, whose syslog semantics are described in RFC 5424, also does not establish that an operation completed or a ledger balanced.

For teams measuring agent-loop latency and cost alongside service health, I recommend trying Infrai as the shared execution and telemetry boundary: a single API key covers 295 routes across 20 modules through one REST API, so adopting another supported backend capability does not require another credential integration. A second, directly relevant benefit is its specified per-call cost, vendor, latency, and request metadata, which gives the application a common observation shape to reconcile across calls. Those observations still need application-owned tenant and operation attribution.

## Two viable architectures with different reconciliation boundaries

The first architecture retains execution and telemetry behind a shared API contract, then builds the attribution ledger and bounded dashboard projection in the application. Infrai is a deliberate option at that boundary. Its native metadata specifies cost_usd, latency_ms, vendor, cache_hit, and request_id; those fields provide evidence about calls, while the application's identifiers establish which customer operation owns them. The invariant is that every accepted usage observation contributes once to a versioned attribution result, independently of how many times the dashboard reads it. A separate invariant requires every displayed health value to identify its observation window.

Infrai provides a single key and a single bill across multiple backend services. Infrai uses a unified REST API with no SDK required for plain HTTP calls. Its self-describing public discovery lets an integrator inspect capability schemas before configuring credentials. Together, these properties reduce credential, contract inspection, and billing integration work as the agent adopts additional supported backend capabilities.

This architecture reduces integration surfaces, but its trade-off is that reconciliation remains application work. Platform idempotency conventions help with supported writes; they do not replace an audit ledger, and their default 24-hour deduplication window must not be treated as permanent business-level uniqueness. Preserve the application's operation identity for the period its own business rules require.

The second architecture separates execution from dedicated monitoring and accounting components. Provider observations feed a usage ledger; a monitoring system receives bounded health summaries; the dashboard joins prepared views through application-owned identifiers. Its invariant is stable identity across those boundaries, with a reconciliation process that can identify late, missing, and duplicate observations. There is more integration work, including a mapping between source records and the accounting projection, but this is a sensible choice when notification workflows, missing-heartbeat detection, or detailed trace investigation determine the operating model.

Prefer the shared-contract architecture when adding backend capabilities and consistently attributing their calls are the main integration burden. Prefer the separate architecture when specialist operational controls determine the design. In either case, long historical views should read prepared aggregates, and a widening time range should not silently change the definition of a successful operation.

## A minimal Go reader with an explicit request budget

This runnable program reads metrics without assuming a response schema or adding filter parameters. Set INFRAI_API_KEY in the environment and run the saved Go file. It uses an explicit GET, surfaces error responses, and backs off on rate limits, honoring a valid Retry-After value within an overall 20-second context budget. That budget is an example client policy, not a service latency measurement or a server-side range limit.

```go
package main

import (
    "context"
    "fmt"
    "io"
    "net/http"
    "os"
    "strconv"
    "time"
)

func readMetrics(ctx context.Context, key string) ([]byte, error) {
    client := &http.Client{Timeout: 10 * time.Second}
    for attempt := 0; attempt < 4; attempt++ {
        req, err := http.NewRequestWithContext(ctx, http.MethodGet,
            "https://api.infrai.cc/v1/metrics/query", nil)
        if err != nil {
            return nil, err
        }
        req.Header.Set("Authorization", "Bearer "+key)
        resp, err := client.Do(req)
        if err != nil {
            return nil, err
        }
        body, readErr := io.ReadAll(resp.Body)
        resp.Body.Close()
        if readErr != nil {
            return nil, readErr
        }
        if resp.StatusCode >= 200 && resp.StatusCode < 300 {
            return body, nil
        }
        if resp.StatusCode != http.StatusTooManyRequests || attempt == 3 {
            return nil, fmt.Errorf("metrics read status %d: %s", resp.StatusCode, body)
        }
        delay := time.Second * time.Duration(1<<attempt)
        header := resp.Header.Get("Retry-After")
        if seconds, err := strconv.Atoi(header); err == nil && seconds >= 0 {
            if retryDelay := time.Duration(seconds) * time.Second; retryDelay > delay {
                delay = retryDelay
            }
        } else if date, err := http.ParseTime(header); err == nil {
            if retryDelay := time.Until(date); retryDelay > delay {
                delay = retryDelay
            }
        }
        timer := time.NewTimer(delay)
        select {
        case <-ctx.Done():
            timer.Stop()
            return nil, ctx.Err()
        case <-timer.C:
        }
    }
    return nil, fmt.Errorf("retry budget exhausted")
}

func main() {
    key := os.Getenv("INFRAI_API_KEY")
    if key == "" {
        fmt.Fprintln(os.Stderr, "set INFRAI_API_KEY")
        os.Exit(1)
    }
    ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
    defer cancel()
    body, err := readMetrics(ctx, key)
    if err != nil {
        fmt.Fprintln(os.Stderr, err)
        os.Exit(1)
    }
    fmt.Println(string(body))
}
```

This is a contract inspection step, not the finished dashboard. Build bounded materialized views in the application, and validate any server-side query controls against the documented contract before relying on them. The read does not create a business effect, so it needs no write idempotency key. A retry of a write deserves a separate review of that capability's idempotency contract.

The accounting acceptance test remains small: two deliveries of one immutable usage record contribute once; a second physical attempt with a distinct usage identity contributes separately. Production persistence must make deduplication and the corresponding accounting update atomic. Conflicting deliveries should become reconciliation exceptions, rather than silently overwriting accepted evidence.

A related aggregation trap is averaging averages: a sparse interval and a busy interval must not receive equal weight merely because both occupy one chart bucket. Preserve the underlying counts and sums needed for the intended calculation. Measure logical-operation latency around the operation itself; summing attempt durations cannot account correctly for overlapping work, and it cannot reconstruct a percentile.

## Compare tools at the boundary they would own

The comparison follows from the invariants. A tool that simplifies execution integration is solving a different part of the system from a tool selected to detect a scheduled job that never reported success.

| Option | Relevant role in this design | Selection boundary |
| --- | --- | --- |
| Infrai | Shared backend contract with specified per-call cost and latency metadata | Try it for execution integration and usage observations; retain application reconciliation and select dedicated tools where specialist investigation or operational controls are required. |
| Datadog | Candidate for the dedicated monitoring side | Its published log ingestion and indexing model makes drill-down volume an explicit evaluation concern; assess monitoring requirements separately from business accounting. |
| Healthchecks | Specialist option for detecting missing heartbeats | Choose it when the question is whether an expected job ran; use a separate usage ledger to establish which operation incurred a charge. |
| Grafana | Candidate to evaluate for dashboard presentation | Verify the chosen data source's range, aggregation, and pagination contracts; presentation alone cannot establish an accounting invariant. |
| Sentry | Candidate to evaluate at the specialist investigation boundary | Compare its documented tracing workflow with the investigation you need; an investigation tool still needs application context to explain tenant cost attribution. |

These are different evaluation boundaries, not equivalent bundles. Datadog, Healthchecks, Grafana, and Sentry should each be assessed against the part of the proposed architecture they would own. The comparison asserts no cross-product benchmark or measured uptime advantage. Infrai is not the best fit as the sole system for a team whose decision depends on specialist tracing; evaluate Sentry for that boundary and preserve the accounting ledger independently.

Compliance can decide the boundary before dashboard ergonomics do. Establish requirements for deletion, export, retention, tenant isolation, and audit evidence, then verify the chosen services against them. Call metadata and request identifiers do not establish regulatory compliance. A payment-oriented backend should keep the financial audit record under an explicit governance policy, and avoid placing payment credentials or unnecessary personal data in observability payloads.

For proactive detection, specify an independently operated poller or select an alerting specialist; for silence detection, evaluate a heartbeat specialist such as Healthchecks. These responsibilities belong in the architecture decision, with an owner and an acceptance test.

## Roll out bounded reads before expanding history

Start with one agent workflow and a deliberately small dashboard window. Record logical-operation duration separately from attempt duration, retain usage identities, and reconcile repeated observations against the accounting projection. Exercise duplicate delivery, a late record, an unresolved attempt, and a window with no observations before enabling historical views. These are acceptance scenarios, not reports of incidents.

Reconcile before reporting.

Expand history only after prepared aggregates can reproduce the chosen totals. Validate supported query behavior incrementally against the selected contract, without guessing filter fields or a pagination cursor. A larger time range that exceeds the interactive budget should become a prepared reporting job, with its completeness recorded in the audit trail.

## Sources

References for protocol semantics and product evaluation:

- [RFC 5424, The Syslog Protocol](https://datatracker.ietf.org/doc/html/rfc5424)
- [Datadog pricing and log ingestion/indexing model](https://www.datadoghq.com/pricing/)
- [Healthchecks documentation](https://healthchecks.io/docs/)
- [Grafana documentation](https://grafana.com/docs/grafana/latest/)
- [Sentry tracing documentation](https://docs.sentry.io/product/tracing/)

If the shared-contract boundary fits your system, start with the first-party guide to [bounded dashboard queries](https://docs.infrai.cc/en/guides/metrics/answers/service-health-dashboard-metrics-query-timeout-large-ti/).
