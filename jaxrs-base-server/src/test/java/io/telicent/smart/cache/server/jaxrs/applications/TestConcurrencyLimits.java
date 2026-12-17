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

import io.telicent.smart.cache.configuration.Configurator;
import io.telicent.smart.cache.configuration.sources.PropertiesSource;
import io.telicent.smart.cache.projectors.utils.concurrency.ConcurrencyLimitConfig;
import io.telicent.smart.cache.server.jaxrs.init.ConcurrencyLimitInit;
import io.telicent.smart.cache.server.jaxrs.model.Problem;
import io.telicent.smart.cache.server.jaxrs.resources.ConcurrencyResource;
import io.telicent.smart.cache.server.jaxrs.utils.RandomPortProvider;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.awaitility.Awaitility;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Verifies concurrency limits against a real server, in particular that permits are released on every completion path
 */
public class TestConcurrencyLimits {
    private static final RandomPortProvider PORT = new RandomPortProvider(24680);

    private final Client client = ClientBuilder.newClient();
    private Server server;

    private static Server buildServer() {
        return ServerBuilder.create()
                            .port(PORT.newPort())
                            .application(ConcurrencyLimitedApplication.class)
                            .withListener(ConcurrencyLimitInit.class)
                            .displayName("Concurrency Limit Tests")
                            .build();
    }

    @BeforeClass
    public void setupServer() throws IOException {
        Configurator.reset();
        this.server = buildServer();
        this.server.start();
    }

    @AfterClass
    public void teardownServer() {
        this.client.close();
        if (this.server != null) {
            this.server.shutdownNow();
        }
    }

    @BeforeMethod
    public void resetResource() {
        ConcurrencyResource.reset(1);
    }

    @AfterMethod
    public void releaseResource() {
        // Ensure a failed test never leaves requests held
        ConcurrencyResource.releaseAll();
        Configurator.reset();
    }

    private WebTarget target(Server server, String path) {
        return this.client.target(server.getBaseUri()).path(path);
    }

    private int inFlight(Server server) {
        return Integer.parseInt(target(server, "/concurrency-status/" + ConcurrencyResource.LIMIT_NAME).request()
                                                                                                  .get(String.class));
    }

    private void awaitNoPermitsHeld() {
        Awaitility.await()
                  .atMost(Duration.ofSeconds(10))
                  .untilAsserted(() -> Assert.assertEquals(inFlight(this.server), 0, "Permit was leaked"));
    }

    private Future<Response> holdRequest(String path) throws InterruptedException {
        Future<Response> held = target(this.server, path).request().async().get();
        Assert.assertTrue(ConcurrencyResource.awaitEntered(), "Request never entered the resource");
        return held;
    }

    @Test
    public void givenRequestHeld_whenAnotherRequestMade_thenRejectedWith503AndRetryAfter() throws Exception {
        // Given
        Future<Response> held = holdRequest("/concurrency/block");
        Assert.assertEquals(inFlight(this.server), 1);

        // When
        try (Response rejected = target(this.server, "/concurrency/block").request(Problem.MEDIA_TYPE, MediaType.TEXT_PLAIN).get()) {
            // Then
            Assert.assertEquals(rejected.getStatus(), Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
            Assert.assertEquals(rejected.getHeaderString(HttpHeaders.RETRY_AFTER), "3");
            Assert.assertEquals(rejected.getMediaType().toString(), Problem.MEDIA_TYPE);
            Problem problem = rejected.readEntity(Problem.class);
            Assert.assertEquals(problem.getTitle(), "Busy");
            Assert.assertEquals(problem.getDetail(), "Only one concurrent request permitted");
        }

        // And once released the held request succeeds and its permit is returned
        ConcurrencyResource.releaseAll();
        try (Response response = held.get(10, TimeUnit.SECONDS)) {
            Assert.assertEquals(response.getStatus(), Response.Status.OK.getStatusCode());
        }
        awaitNoPermitsHeld();
    }

    @Test
    public void givenRequestHeld_whenRequestingUnlimitedOrDifferentlyLimitedResources_thenNotRejected() throws
            Exception {
        // Given
        Future<Response> held = holdRequest("/concurrency/block");

        // When and Then - health is not limited
        try (Response health = target(this.server, "/healthz").request(MediaType.APPLICATION_JSON).get()) {
            Assert.assertNotEquals(health.getStatus(), Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
        }
        // And a method level limit replaces the class level limit
        try (Response other = target(this.server, "/concurrency/other").request().get()) {
            Assert.assertEquals(other.getStatus(), Response.Status.OK.getStatusCode());
        }

        ConcurrencyResource.releaseAll();
        held.get(10, TimeUnit.SECONDS).close();
        awaitNoPermitsHeld();
    }

    @Test
    public void givenResourceThrows_whenRequested_thenPermitReleased() {
        // Given, When
        try (Response response = target(this.server, "/concurrency/fail").request().get()) {
            // Then
            Assert.assertEquals(response.getStatus(), Response.Status.INTERNAL_SERVER_ERROR.getStatusCode());
        }
        awaitNoPermitsHeld();
    }

    @Test
    public void givenStreamingFailsPartWay_whenRequested_thenPermitReleased() {
        // Given, When
        try (Response response = target(this.server, "/concurrency/stream-fail").request().get()) {
            response.readEntity(String.class);
        } catch (Exception e) {
            // Expected, the response is truncated
        }

        // Then
        awaitNoPermitsHeld();
    }

    @Test
    public void givenStreamingResponse_whenClientDisconnects_thenPermitReleased() throws Exception {
        // Given
        try (Socket socket = new Socket("localhost", this.server.getPort())) {
            OutputStream out = socket.getOutputStream();
            out.write(("GET /concurrency/stream-forever HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(
                    StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            Assert.assertTrue(in.readNBytes(1024).length > 0, "Should have started receiving a response");
            Assert.assertTrue(ConcurrencyResource.awaitEntered());
            Assert.assertEquals(inFlight(this.server), 1);

            // When - the client disconnects mid-stream (socket closed by try-with-resources)
        }

        // Then
        awaitNoPermitsHeld();
    }

    @Test
    public void givenAsyncResource_whenSuspended_thenPermitHeldUntilResumed() throws Exception {
        // Given
        Future<Response> held = holdRequest("/concurrency/async");

        // When - the resource method has returned but the request is still in-flight
        Assert.assertEquals(inFlight(this.server), 1);
        ConcurrencyResource.releaseAll();

        // Then
        try (Response response = held.get(10, TimeUnit.SECONDS)) {
            Assert.assertEquals(response.getStatus(), Response.Status.OK.getStatusCode());
        }
        awaitNoPermitsHeld();
    }

    @Test
    public void givenLaterFilterAborts_whenRequested_thenPermitReleased() {
        // Given, When
        try (Response response = target(this.server, "/concurrency/block").request()
                                                                          .header(ConcurrencyLimitedApplication.ABORT_HEADER,
                                                                                  "true")
                                                                          .get()) {
            // Then
            Assert.assertEquals(response.getStatus(), 418);
        }
        awaitNoPermitsHeld();
    }

    @Test
    public void givenManySequentialRequests_whenCompleted_thenNoPermitsLeaked() {
        // Given, When
        for (int i = 0; i < 20; i++) {
            try (Response response = target(this.server, "/concurrency/other").request().get()) {
                Assert.assertEquals(response.getStatus(), Response.Status.OK.getStatusCode());
            }
            try (Response response = target(this.server, "/concurrency/fail").request().get()) {
                Assert.assertEquals(response.getStatus(), Response.Status.INTERNAL_SERVER_ERROR.getStatusCode());
            }
        }

        // Then - if any permit leaked the limit of 1 would now reject every request
        awaitNoPermitsHeld();
    }

    @Test
    public void givenConcurrencyLimitsDisabled_whenRequestsMade_thenNotLimited() throws Exception {
        // Given
        Properties properties = new Properties();
        properties.put(ConcurrencyLimitConfig.DISABLE_CONCURRENCY_LIMITS, "true");
        Configurator.setSingleSource(new PropertiesSource(properties));
        ConcurrencyResource.reset(2);
        Server disabled = buildServer();
        try {
            disabled.start();

            // When
            Future<Response> first = target(disabled, "/concurrency/block").request().async().get();
            Future<Response> second = target(disabled, "/concurrency/block").request().async().get();

            // Then - both requests are in-flight at the same time
            Assert.assertTrue(ConcurrencyResource.awaitEntered(), "Both requests should be in-flight");
            Assert.assertEquals(inFlight(disabled), -1, "No engine should be configured");
            ConcurrencyResource.releaseAll();
            Assert.assertEquals(first.get(10, TimeUnit.SECONDS).getStatus(), Response.Status.OK.getStatusCode());
            Assert.assertEquals(second.get(10, TimeUnit.SECONDS).getStatus(), Response.Status.OK.getStatusCode());
        } finally {
            disabled.shutdownNow();
        }
    }
}
