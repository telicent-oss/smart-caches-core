# Convert JMH throughput results to github-action-benchmark's explicit
# higher-is-better format. Preserve parameter names so JWT history stays comparable.
if type != "array" or length == 0 then
  error("Expected a non-empty JMH result array")
else
  map(
    if .mode != "thrpt" or (.primaryMetric.scoreUnit | startswith("ops/") | not)
       or (.primaryMetric.score | type) != "number" or .primaryMetric.score <= 0 then
      error("Expected a positive JMH throughput score in ops/time")
    else
      {
        name: (.benchmark + (if (.params // {} | length) > 0
          then " ( " + (.params | tojson) + " )" else "" end)),
        unit: .primaryMetric.scoreUnit,
        value: .primaryMetric.score,
        extra: ("iterations: \(.measurementIterations)\nforks: \(.forks)\nthreads: \(.threads)")
      }
    end
  )
end
