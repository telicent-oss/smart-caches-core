/**
 * Copyright (C) Telicent Ltd
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.telicent.smart.caches.benchmarks;

import io.telicent.smart.cache.distribution.lifecycle.ApplicationState;
import io.telicent.smart.cache.distribution.lifecycle.DistributionLifecycleState;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAcknowledgement;
import io.telicent.smart.cache.distribution.lifecycle.events.LifecycleAction;
import io.telicent.smart.cache.distribution.lifecycle.events.utils.LifecycleStateTransition;
import io.telicent.smart.cache.distribution.lifecycle.events.utils.ApplicationStateUpdate;
import io.telicent.smart.cache.distribution.lifecycle.store.apps.AppDistributionLifecycleStoreFile;
import io.telicent.smart.cache.distribution.lifecycle.store.apps.LegacyJsonStore;
import io.telicent.smart.cache.distribution.lifecycle.store.DistributionLifecycleStateStore;
import io.telicent.smart.cache.payloads.Envelope;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Manual fixed-workload comparison. Run each backend in separate JVMs and repeat the process.
 * Seeding is outside timing; deletion cases already contain 90% Deleted distributions. Each timed
 * transition adds an action, Requested and Completed acknowledgements. Warmup and seed/import/reopen
 * times are separate from mutation measurements. This is not a substitute for JMH or application load tests.
 */
public final class AppLifecycleStoreFileBenchmark {
    private AppLifecycleStoreFileBenchmark() { }
    private static volatile long checksum;

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || !("file".equals(args[0]) || "h2".equals(args[0]))) {
            throw new IllegalArgumentException("Usage: <file|h2> <samples> <distributions> [distributions...]");
        }
        String backend = args[0];
        int samples = Integer.parseInt(args[1]);
        if (samples <= 0) { throw new IllegalArgumentException("Samples must be positive"); }
        // Exercise serialization, persistence, acknowledgements, reads and both transition paths off-clock.
        for (int i = 0; i < 5; i++) {
            run(backend, 1000, 100, false, false);
            run(backend, 1000, 100, true, false);
        }
        System.out.println("backend,phase,distributions,history_actions_before,samples,seed_bytes,final_store_bytes,seed_open_ms,restart_ms,mean_transition_ms,p50_transition_ms,p95_transition_ms,mean_mutation_ms,ns_per_lookup");
        for (int i = 2; i < args.length; i++) {
            int count = Integer.parseInt(args[i]);
            if (count < 10) { throw new IllegalArgumentException("At least 10 distributions are required"); }
            run(backend, count, Math.min(samples, count), false, true);
            run(backend, count, Math.min(samples, count - count * 9 / 10), true, true);
        }
    }

    private static String distribution(int index) {
        return "https://data.telicent.example/distributions/550e8400-e29b-41d4-a716-" + String.format(Locale.ROOT, "%012d", index);
    }

    private static LifecycleAction action(int index, DistributionLifecycleState from, DistributionLifecycleState to) {
        return LifecycleAction.builder()
                .eventId(UUID.nameUUIDFromBytes((index + ":" + to).getBytes(StandardCharsets.UTF_8)))
                .distributionId(distribution(index))
                .datasetId("https://data.telicent.example/datasets/enterprise-source-collection")
                .user("distribution-publisher@telicent.example")
                .state(LifecycleStateTransition.builder().from(from).to(to).build()).build();
    }

    private static LifecycleAcknowledgement ack(UUID eventId, String distributionId, ApplicationState state) {
        return LifecycleAcknowledgement.builder().eventId(eventId).distributionId(distributionId)
                .state(new ApplicationStateUpdate(state)).build();
    }

    private static void seed(File file, int count, boolean deletion) throws Exception {
        Map<UUID, LifecycleAction> actions = new LinkedHashMap<>();
        Map<UUID, ApplicationState> states = new LinkedHashMap<>();
        Map<String, DistributionLifecycleState> distributions = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            LifecycleAction registered = action(i, DistributionLifecycleState.Unregistered, DistributionLifecycleState.Registered);
            actions.put(registered.getEventId(), registered);
            states.put(registered.getEventId(), ApplicationState.Completed);
            distributions.put(registered.getDistributionId(), DistributionLifecycleState.Registered);
            if (deletion) {
                LifecycleAction active = action(i, DistributionLifecycleState.Registered, DistributionLifecycleState.Active);
                actions.put(active.getEventId(), active);
                states.put(active.getEventId(), ApplicationState.Completed);
                distributions.put(active.getDistributionId(), DistributionLifecycleState.Active);
                if (i < count * 9 / 10) {
                    LifecycleAction deleted = action(i, DistributionLifecycleState.Active, DistributionLifecycleState.Deleted);
                    actions.put(deleted.getEventId(), deleted);
                    states.put(deleted.getEventId(), ApplicationState.Completed);
                    distributions.put(deleted.getDistributionId(), DistributionLifecycleState.Deleted);
                }
            }
        }
        Envelope.JSON.writeValue(file, Map.of("application", "benchmark", "sourceId", "benchmark-source",
                "actions", actions, "states", states, "distributions", distributions, "ingestStatuses", Map.of()));
    }

    private static DistributionLifecycleStateStore open(String backend, File file) {
        return "h2".equals(backend) ? AppDistributionLifecycleStoreFile.builder().app("benchmark").stateFile(file).build()
                : LegacyJsonStore.builder().app("benchmark").stateFile(file).build();
    }

    private static void run(String backend, int count, int samples, boolean deletion, boolean report) throws Exception {
        var directory = Files.createTempDirectory("lifecycle-growth-");
        File file = directory.resolve("state.json").toFile();
        try {
            seed(file, count, deletion);
            long seedBytes = file.length();
            long start = System.nanoTime();
            try (var ignored = open(backend, file)) { /* Finish first-time import before measuring restart. */ }
            double seedOpenMs = (System.nanoTime() - start) / 1_000_000.0;
            long restart = System.nanoTime();
            long[] elapsed = new long[samples];
            double restartMs;
            double readNs;
            try (var store = open(backend, file)) {
                restartMs = (System.nanoTime() - restart) / 1_000_000.0;
                int first = deletion ? count * 9 / 10 : 0;
                LifecycleAction[] mutations = new LifecycleAction[samples];
                LifecycleAcknowledgement[] requested = new LifecycleAcknowledgement[samples];
                LifecycleAcknowledgement[] completed = new LifecycleAcknowledgement[samples];
                for (int i = 0; i < samples; i++) {
                    mutations[i] = action(first + i, deletion ? DistributionLifecycleState.Active : DistributionLifecycleState.Registered,
                                          deletion ? DistributionLifecycleState.Deleted : DistributionLifecycleState.Active);
                    requested[i] = ack(mutations[i].getEventId(), mutations[i].getDistributionId(), ApplicationState.Requested);
                    completed[i] = ack(mutations[i].getEventId(), mutations[i].getDistributionId(), ApplicationState.Completed);
                }
                for (int i = 0; i < samples; i++) {
                    long before = System.nanoTime();
                    store.add(mutations[i]);
                    store.add("benchmark", requested[i]);
                    store.add("benchmark", completed[i]);
                    elapsed[i] = System.nanoTime() - before;
                }
                String[] lookups = new String[101];
                for (int i = 0; i < 100; i++) { lookups[i] = distribution(i % count); }
                lookups[100] = "urn:unknown-distribution";
                long value = 0;
                for (int i = 0; i < 100_000; i++) { value += store.getLifecycleState(lookups[i % lookups.length]).ordinal(); }
                long readStart = System.nanoTime();
                for (int i = 0; i < 1_000_000; i++) { value += store.getLifecycleState(lookups[i % lookups.length]).ordinal(); }
                readNs = (System.nanoTime() - readStart) / 1_000_000.0;
                checksum = value;
            }
            if (report) {
                long size = "h2".equals(backend) ? new File(file + ".h2.mv.db").length() : file.length();
                double mean = Arrays.stream(elapsed).average().orElseThrow() / 1_000_000.0;
                Arrays.sort(elapsed);
                System.out.printf(Locale.ROOT, "%s,%s,%d,%d,%d,%d,%d,%.3f,%.3f,%.4f,%.4f,%.4f,%.4f,%.1f%n",
                        backend, deletion ? "deleted" : "active", count, deletion ? count * 2 + count * 9 / 10 : count,
                        samples, seedBytes, size, seedOpenMs, restartMs, mean, elapsed[(samples - 1) / 2] / 1_000_000.0,
                        elapsed[(int) Math.ceil(samples * 0.95) - 1] / 1_000_000.0, mean / 3, readNs);
            }
        } finally {
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) { Files.deleteIfExists(path); }
            }
        }
    }
}
