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
package io.telicent.smart.cache.server.jaxrs.resources;

import io.telicent.smart.cache.server.jaxrs.annotations.ConcurrencyLimit;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.Suspended;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Test resource whose requests can be held in-flight, and made to complete in various ways, so that concurrency limit
 * permit release can be verified
 */
@Path("/concurrency")
@ConcurrencyLimit(name = ConcurrencyResource.LIMIT_NAME, maxConcurrency = 1, retryAfterSeconds = 3, errorTitle = "Busy", errorDetail = "Only one concurrent request permitted")
public class ConcurrencyResource {

    public static final String LIMIT_NAME = "test-concurrency";
    public static final String OTHER_LIMIT_NAME = "test-concurrency-other";
    private static final Duration MAX_HOLD = Duration.ofSeconds(30);

    private static volatile CountDownLatch entered = new CountDownLatch(1);
    private static volatile CountDownLatch release = new CountDownLatch(1);

    /**
     * Resets the latches
     *
     * @param expectedEntries How many requests are expected to enter before {@link #awaitEntered()} returns
     */
    public static void reset(int expectedEntries) {
        entered = new CountDownLatch(expectedEntries);
        release = new CountDownLatch(1);
    }

    /**
     * Waits for the expected number of requests to be in-flight inside the resource
     *
     * @return True if they entered, false if timed out
     * @throws InterruptedException Thrown if interrupted
     */
    public static boolean awaitEntered() throws InterruptedException {
        return entered.await(MAX_HOLD.toSeconds(), TimeUnit.SECONDS);
    }

    /**
     * Releases all held requests
     */
    public static void releaseAll() {
        release.countDown();
    }

    private static void hold() throws InterruptedException {
        entered.countDown();
        if (!release.await(MAX_HOLD.toSeconds(), TimeUnit.SECONDS)) {
            throw new IllegalStateException("Request was never released by the test");
        }
    }

    @GET
    @Path("/block")
    @Produces(MediaType.TEXT_PLAIN)
    public Response block() throws InterruptedException {
        hold();
        return Response.ok("done").build();
    }

    @GET
    @Path("/fail")
    public Response fail() {
        throw new IllegalStateException("Simulated resource failure");
    }

    @GET
    @Path("/stream-fail")
    @Produces(MediaType.TEXT_PLAIN)
    public Response streamFail() {
        StreamingOutput output = out -> {
            out.write("partial".getBytes(StandardCharsets.UTF_8));
            out.flush();
            throw new IOException("Simulated failure while streaming");
        };
        return Response.ok(output).build();
    }

    @GET
    @Path("/stream-forever")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response streamForever() {
        StreamingOutput output = out -> {
            byte[] chunk = new byte[64 * 1024];
            long deadline = System.nanoTime() + MAX_HOLD.toNanos();
            entered.countDown();
            // Keep writing until the client goes away, at which point a write fails
            while (System.nanoTime() < deadline) {
                out.write(chunk);
                out.flush();
            }
        };
        return Response.ok(output).build();
    }

    @GET
    @Path("/async")
    @Produces(MediaType.TEXT_PLAIN)
    public void async(@Suspended AsyncResponse response) {
        Thread.ofVirtual().start(() -> {
            try {
                hold();
                response.resume("done");
            } catch (Exception e) {
                response.resume(e);
            }
        });
    }

    @GET
    @Path("/other")
    @Produces(MediaType.TEXT_PLAIN)
    @ConcurrencyLimit(name = OTHER_LIMIT_NAME, maxConcurrency = 1)
    public Response other() {
        return Response.ok("other").build();
    }
}
