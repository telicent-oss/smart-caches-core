# Benchmarks

Build the benchmark JAR with `mvn -pl benchmarks -am -DskipTests package`.
Run a suite with `java -jar benchmarks/target/benchmarks.jar TelicentAuthorizationEngineBenchmark`
or substitute `JwtParsingBenchmark`.

The authorization fixtures validate their outcomes in trial setup, outside the timed methods:

- `authorizeSecureSuccess` satisfies both the roles and permissions policies and returns `ALLOWED`.
- `authorizeSecureDenied` is authenticated and satisfies the roles policy, but lacks the required
  `secure:read` permission and returns `DENIED`.

The effective number of required permissions is the smaller of `policyPermissionsCount` and
`userPermissionsCount`, so the success fixture can satisfy the policy in every parameter combination.

The weekly workflow publishes these corrected fixtures under **Run Auth Engine Benchmark v2**.
Its first run establishes a fresh baseline. The original series remains available as historical data,
but measured different paths: the old success fixture returned `DENIED`, and the old denied fixture
returned `NOT_APPLICABLE`. JWT fixtures and their series name are unchanged.

Both suites use throughput: higher `ops/us` is better. `.github/scripts/jmh-throughput.jq` converts JMH JSON into
the action's `customBiggerIsBetter` format because its `jmh` tool treats scores as lower-is-better.
The converter rejects time-based modes and non-positive scores rather than publish them in the wrong
direction. The existing 200% alert threshold now flags throughput falling below half the previous
result, rather than throughput doubling.

JWT execution and publishing depend on their own prerequisites, so an authorization benchmark or
alert failure does not skip the JWT suite. The job still fails when either suite reports a regression.
