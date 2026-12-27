# Tracing

A trace follows one request through the API, the background tasks it schedules and the calls either
makes to other services (KAN-187). Micrometer Tracing records it on the OpenTelemetry SDK; both come
with Spring Boot's OpenTelemetry starter.

## What works without any setting

Every request and every task run has a trace. Its `traceId` and `spanId` are in each log line beside
the `requestId`, so `dc logs app | grep <trace id>` shows a request together with the tasks it
started. Nothing is sent anywhere.

A task whose data implements `RequestIdTaskData` stores the trace it was scheduled in next to the
request id, so its run continues that trace, on whichever instance or worker picks it up and however
much later. A retry is another span of the same trace. Recurring jobs start a trace of their own.

## Sending traces

Set these in the environment's `deploy/.env` and restart the app:

| Setting | What it is |
|---|---|
| `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` | Where spans go, over OTLP and HTTP. For Grafana Cloud, the stack's OTLP endpoint with `/v1/traces` added. Tracing is off while it is not set. Leave it out rather than empty: an empty address stops the start. Production refuses one without `https://` |
| `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_HEADERS_AUTHORIZATION` | The `Authorization` header, made as for [metrics](metrics.md#setting-up-grafana-cloud) from a token whose policy allows **traces: Write**. The metrics token can't send traces |
| `TRACING_SAMPLING_PROBABILITY` | The share of traces recorded and sent, from 0 to 1; `0.1` unless set |

Sampling is decided from the trace id alone. So a request and its tasks are kept or dropped
together, and a caller can't have its requests recorded by sending a `traceparent` header that asks
for it. If the service can't be reached, the app logs a warning, drops those spans and keeps working.

## What a span holds

The route template, method, status and outcome of a request; the host and outcome of an outgoing
call; the name of a task. `SpanPrivacyConfiguration` removes what could hold personal data or a
secret before a span leaves:

- the full address (`http.url`), which carries guests' order tokens, and customers' streets and our
  key in calls to Google;
- the text of an exception. Its type stays, and the message is in the log, masked, under the same
  trace id.

Never put a name, address, token or a tenant's, user's or order's id in a span or observation of our
own.

Live order streams (KAN-107) last minutes by design and are not traced.
