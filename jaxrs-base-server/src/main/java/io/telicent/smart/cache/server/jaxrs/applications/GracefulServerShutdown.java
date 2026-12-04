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
package io.telicent.smart.cache.server.jaxrs.applications;

import org.glassfish.grizzly.EmptyCompletionHandler;
import org.glassfish.grizzly.filterchain.Filter;
import org.glassfish.grizzly.filterchain.FilterChainContext;
import org.glassfish.grizzly.filterchain.ShutdownEvent;
import org.glassfish.grizzly.http.server.HttpServer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * Runs Grizzly's filter shutdown tasks with an owned executor. Grizzly 4.0.2's NetworkListener creates an executor
 * during graceful shutdown but skips its cleanup when a task is cancelled at the deadline, leaking non-daemon threads.
 * Sending the same shutdown event ourselves preserves request draining without invoking that listener path.
 */
final class GracefulServerShutdown {
    private GracefulServerShutdown() { }

    @SuppressWarnings("java:S2095")
    static void stop(HttpServer server, long gracePeriod, TimeUnit unit) throws IOException {
        boolean unlimited = gracePeriod < 0;
        long budget = unlimited ? Long.MAX_VALUE : unit.toNanos(gracePeriod);
        long started = System.nanoTime();
        ExecutorService executor = Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "smart-cache-http-shutdown");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<CompletableFuture<List<Callable<Filter>>>> notifications = new ArrayList<>();
            for (var listener : server.getListeners()) {
                if (listener.getServerConnection() == null) continue;
                var event = new ShutdownEvent(gracePeriod, unit);
                var notified = new CompletableFuture<List<Callable<Filter>>>();
                notifications.add(notified);
                listener.getFilterChain().fireEventDownstream(listener.getServerConnection(), event,
                        new EmptyCompletionHandler<FilterChainContext>() {
                            @Override public void completed(FilterChainContext result) {
                                notified.complete(new ArrayList<>(event.getShutdownTasks()));
                            }
                            @Override public void failed(Throwable failure) { notified.completeExceptionally(failure); }
                            @Override public void cancelled() { notified.cancel(false); }
                        });
            }
            List<Callable<Filter>> tasks = new ArrayList<>();
            for (var notified : notifications) {
                tasks.addAll(unlimited ? notified.get() : notified.get(remaining(started, budget), TimeUnit.NANOSECONDS));
            }
            List<Future<Filter>> results = unlimited ? executor.invokeAll(tasks)
                    : executor.invokeAll(tasks, remaining(started, budget), TimeUnit.NANOSECONDS);
            for (var result : results) {
                if (!result.isCancelled()) result.get();
            }
        } catch (TimeoutException | CancellationException expected) {
            // The grace period expired; force transport shutdown below.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while stopping the server", e);
        } catch (ExecutionException e) {
            throw new IOException("Failed to stop the server", e.getCause());
        } finally {
            executor.shutdownNow();
            server.shutdownNow();
        }
    }

    private static long remaining(long started, long budget) {
        return Math.max(0, budget - (System.nanoTime() - started));
    }
}
