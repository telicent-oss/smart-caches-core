# Concurrency Limits in JAX-RS Base Server

In `1.12.3` the `jaxrs-base-server` module added a concurrency limiting feature, applied via a `@ConcurrencyLimit`
annotation on resource classes or methods.  It complements [rate limits](rate-limits.md):

- **Rate limits** bound how often requests may *start*.
- **Concurrency limits** bound how many requests may be *in-flight* at once, so slow requests cannot exhaust server
  threads.

When a limit is exceeded the request is rejected with a `503 Service Unavailable` [error](#error-response).

## Minimal Concurrency Limit

```java
@ConcurrencyLimit(
  name = "query",
  maxConcurrency = 10
)
```

Both fields are mandatory, `maxConcurrency` intentionally has no default.  The above allows at most 10 requests to the
annotated resource(s) to be in-flight at once.

A request holds its permit until it has fully completed, including writing a streamed response body, and the permit is
released however the request ends (success, exception or client disconnect).

## Shared Limits

Limits are global, all users share a limit.  Resources annotated with the same `name` share a single limit, so they
**MUST** also declare the same `maxConcurrency` and `waitTime`, otherwise requests fail with a
[misconfiguration](#misconfiguration) error.

Limits apply per server instance, e.g. 3 replicas with `maxConcurrency = 10` allow up to 30 requests in total.

## One Limit Per Request

At most one limit applies to a request.  If both a resource method and its class are annotated, the method annotation
applies, replacing the class annotation.

## Choosing a Value

`maxConcurrency` **SHOULD** be lower than the server's request thread pool size, otherwise the limit cannot prevent
thread exhaustion.

Do not annotate health or readiness endpoints, they must keep responding while the server is busy.

## Waiting for a Permit

The optional `waitTime` field (milliseconds, default `0`) lets a request wait for a permit before being rejected:

```java
@ConcurrencyLimit(
  name = "query",
  maxConcurrency = 10,
  waitTime = 100
)
```

> This **MUST** be used with caution, a waiting request blocks a server thread, which is what this feature aims to
> protect.  Keep it short or leave it at `0`.

## Error Response

Exceeded requests receive a `503 Service Unavailable` [RFC 7807 Problem][1] response with a `Retry-After` header.  The
optional `errorTitle`, `errorDetail` and `retryAfterSeconds` (default `1`) fields customise these.

## Configuration

Concurrency limiting is configured by the `ConcurrencyLimitInit`, which is automatically discovered when using
[`withAutoConfigInitialisation()`](config.md#serverconfiginit).

| Variable                                 | Default | Purpose                                                                                         |
|------------------------------------------|---------|-------------------------------------------------------------------------------------------------|
| `DISABLE_CONCURRENCY_LIMITS`             | `false` | Set to `true` to disable concurrency limit enforcement.                                         |
| `CONCURRENCY_LIMIT_DISCOVERY_CACHE_SIZE` | `100`   | Cache size for resource to limit mappings, size based on the number of resource methods in use. |

### Overriding Concurrency Limits

Limits can be overridden at runtime using the limit `name` in environment variable form, e.g. `query` becomes
`QUERY`:

- `CONCURRENCY_LIMIT_OVERRIDE_<name>_MAX`: Overrides `maxConcurrency`.
- `CONCURRENCY_LIMIT_OVERRIDE_<name>_TIMEOUT`: Overrides `waitTime`.

### Misconfiguration

Requests fail with a `500 Internal Server Error` if:

- A resource has a `@ConcurrencyLimit` but `ConcurrencyLimitInit` was not registered.
- Limits sharing a name declare different values.
- An override is invalid, e.g. a `MAX` of `0`.

### Disabling Concurrency Limits

Either set `DISABLE_CONCURRENCY_LIMITS` to `true`, or override `AbstractApplication.isConcurrencyLimitingEnabled()` to
return `false`.

## Metrics

The following OpenTelemetry metrics are emitted, all except `not-applicable` and `invalid` have a `limit` attribute:

- `concurrency.limit.permitted` - Requests that acquired a permit.
- `concurrency.limit.exceeded` - Requests rejected with a `503 Service Unavailable`.
- `concurrency.limit.not-applicable` - Requests to which no limit applied.
- `concurrency.limit.invalid` - Requests rejected due to [misconfiguration](#misconfiguration).
- `concurrency.limit.in-flight` - Gauge of requests currently holding a permit.
- `concurrency.limit.max` - Gauge of the effective `maxConcurrency`, including overrides.

## Non JAX-RS Applications

Applications not using JAX-RS, e.g. servlet based ones, can use the `ConcurrencyLimitingEngine` from `projectors-core`
directly, releasing the permit when the request completes:

```java
ConcurrencyLimitResult result = engine.acquire(request);
if (result.isRejected()) {
    // Reject the request
    return;
}
try (ConcurrencyPermit permit = result.getPermit()) {
    chain.doFilter(request, response);
}
```

[1]: https://datatracker.ietf.org/doc/html/rfc7807
