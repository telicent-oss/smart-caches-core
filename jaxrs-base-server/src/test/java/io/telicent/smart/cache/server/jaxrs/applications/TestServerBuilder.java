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

import io.telicent.smart.cache.server.jaxrs.init.RateLimitInit;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.Test;

import java.io.IOException;

import static org.apache.commons.lang3.Strings.CS;

public class TestServerBuilder {

    @Test
    public void baseUriPreservesSchemeForExplicitAndWildcardHosts() {
        for (String scheme : new String[] { "http", "https" }) {
            for (String host : new String[] { "example.com", ServerBuilder.DEFAULT_HOSTNAME }) {
                var context = new org.glassfish.grizzly.servlet.WebappContext("Test", "/graph");
                var uri = java.net.URI.create(scheme + "://" + host + ":8443");
                try (var server = new Server(new org.glassfish.grizzly.http.server.HttpServer(), uri, context, "Test")) {
                    String expectedHost = host.equals(ServerBuilder.DEFAULT_HOSTNAME) ? "localhost" : host;
                    Assert.assertEquals(server.getBaseUri(), scheme + "://" + expectedHost + ":8443/graph");
                }
            }
        }
    }

    private final Client client = ClientBuilder.newClient();

    @AfterClass
    public void teardown() {
        this.client.close();
    }

    @SuppressWarnings("resource")
    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*application class.*")
    public void build_server_bad_01() {
        ServerBuilder.create().build();
    }

    @SuppressWarnings("resource")
    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*port.*")
    public void build_server_bad_02() {
        ServerBuilder.create().application(MockApplication.class).build();
    }

    @SuppressWarnings("resource")
    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*display name.*")
    public void build_server_bad_03() {
        ServerBuilder.create().application(MockApplication.class).port(1234).build();
    }

    @SuppressWarnings("resource")
    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*valid URI")
    public void build_server_bad_04() {
        ServerBuilder.create()
                     .application(MockApplication.class)
                     .port(1234)
                     .displayName("Test")
                     .hostname("foo bar")
                     .build();
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = ".*valid port.*")
    public void build_server_bad_port_01() {
        ServerBuilder.create().port(-100);
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = ".*valid port.*")
    public void build_server_bad_port_02() {
        ServerBuilder.create().port(1234567);
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Context path.*")
    public void build_server_bad_context_path_01() {
        ServerBuilder.create().contextPath("foo");
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Context path.*")
    public void build_server_bad_context_path_02() {
        ServerBuilder.create().contextPath("foo");
    }

    @Test(expectedExceptions = IllegalArgumentException.class, expectedExceptionsMessageRegExp = "Context path.*")
    public void build_server_bad_context_path_03() {
        ServerBuilder.create().contextPath("/foo/");
    }

    private void verifyHealthy(Server server) throws IOException {
        server.start();
        WebTarget target = this.client.target(server.getBaseUri()).path("/healthz");
        Assert.assertTrue(CS.startsWith(target.getUri().toString(), server.getBaseUri()));
        try (Response response = target.request(MediaType.APPLICATION_JSON_TYPE).get()) {
            Assert.assertEquals(response.getStatus(), Response.Status.NO_CONTENT.getStatusCode());
        } finally {
            server.shutdownNow();
        }
    }

    @Test
    public void build_server_01() throws IOException {
        Server server =
                ServerBuilder.create()
                             .application(MockApplication.class)
                             .withListener(RateLimitInit.class)
                             .port(1234)
                             .displayName("Test")
                             .build();
        Assert.assertEquals(server.getDisplayName(), "Test");
        Assert.assertEquals(server.getHostname(), ServerBuilder.DEFAULT_HOSTNAME);
        Assert.assertEquals(server.getPort(), 1234);
        Assert.assertEquals(server.getBaseUri(), "http://localhost:1234/");

        verifyHealthy(server);
    }

    @Test
    public void build_server_02() throws IOException {
        Server server =
                ServerBuilder.create()
                             .application(MockApplication.class)
                             .port(56780)
                             .contextPath(ServerBuilder.ROOT_CONTEXT)
                             .displayName("Test")
                             .build();
        Assert.assertEquals(server.getDisplayName(), "Test");
        Assert.assertEquals(server.getHostname(), ServerBuilder.DEFAULT_HOSTNAME);
        Assert.assertEquals(server.getPort(), 56780);
        Assert.assertEquals(server.getBaseUri(), "http://localhost:56780/");

        verifyHealthy(server);
    }

    @Test
    public void build_server_03() throws IOException {
        Server server =
                ServerBuilder.create()
                             .application(MockApplication.class)
                             .port(56780)
                             .contextPath("/a/unit/test")
                             .displayName("Test")
                             .build();
        Assert.assertEquals(server.getDisplayName(), "Test");
        Assert.assertEquals(server.getHostname(), ServerBuilder.DEFAULT_HOSTNAME);
        Assert.assertEquals(server.getPort(), 56780);
        Assert.assertEquals(server.getBaseUri(), "http://localhost:56780/a/unit/test");

        verifyHealthy(server);
    }

    @Test
    public void build_server_04() throws IOException {
        Server server =
                ServerBuilder.create()
                             .application(MockApplication.class)
                             .port(56780)
                             .contextPath("/a/unit/test")
                             .rootContextPath()
                             .displayName("Test")
                             .build();
        Assert.assertEquals(server.getDisplayName(), "Test");
        Assert.assertEquals(server.getHostname(), ServerBuilder.DEFAULT_HOSTNAME);
        Assert.assertEquals(server.getPort(), 56780);
        Assert.assertEquals(server.getBaseUri(), "http://localhost:56780/");

        verifyHealthy(server);
    }
    @Test
    public void mountedServletSharesFiltersAndContextWithJaxRsOnEphemeralPort() throws Exception {
        try (Server server = ServerBuilder.create().application(MockApplication.class).port(0)
                .hostname("127.0.0.1").displayName("Mounted servlet test").withMaxThreads(4)
                .withContextAttribute("mounted.value", "shared")
                .withFilter("/*", (request, response, chain) -> {
                    ((jakarta.servlet.http.HttpServletResponse) response).setHeader("X-Mounted", "filtered");
                    chain.doFilter(request, response);
                })
                .withServlet("/native", new jakarta.servlet.http.HttpServlet() {
                    @Override protected void doGet(jakarta.servlet.http.HttpServletRequest request,
                            jakarta.servlet.http.HttpServletResponse response) throws IOException {
                        response.getWriter().write((String) request.getServletContext().getAttribute("mounted.value"));
                    }
                    @Override protected void doPost(jakarta.servlet.http.HttpServletRequest request,
                            jakarta.servlet.http.HttpServletResponse response) throws IOException {
                        request.getInputStream().transferTo(response.getOutputStream());
                    }
                }).build()) {
            server.start();
            Assert.assertTrue(server.getPort() > 0);
            try (var http = java.net.http.HttpClient.newHttpClient()) {
                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.getBaseUri() + "/native"))
                        .timeout(java.time.Duration.ofSeconds(5))
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString("upgrade body")).build();
                var response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(response.statusCode(), 200);
                Assert.assertEquals(response.body(), "upgrade body");
            }

            try (Response response = client.target(server.getBaseUri()).path("native").request().get()) {
                Assert.assertEquals(response.getStatus(), 200);
                Assert.assertEquals(response.getHeaderString("X-Mounted"), "filtered");
                Assert.assertEquals(response.readEntity(String.class), "shared");
            }
            try (Response response = client.target(server.getBaseUri()).path("version-info").request().get()) {
                Assert.assertEquals(response.getStatus(), 200);
                Assert.assertEquals(response.getHeaderString("X-Mounted"), "filtered");
            }
        }
    }

    @Test
    public void probeHandlerAnswersWhileEveryWorkerIsBusy() throws Exception {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch busy = new java.util.concurrent.CountDownLatch(2);
        try (Server server = ServerBuilder.create().application(MockApplication.class).port(0)
                .hostname("127.0.0.1").displayName("Probe handler test").withMaxThreads(2)
                .withServlet("/slow", new jakarta.servlet.http.HttpServlet() {
                    @Override protected void doGet(jakarta.servlet.http.HttpServletRequest request,
                            jakarta.servlet.http.HttpServletResponse response) throws IOException {
                        busy.countDown();
                        try {
                            release.await(30, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        response.getWriter().write("slow");
                    }
                })
                .withServlet("/fast", new jakarta.servlet.http.HttpServlet() {
                    @Override protected void doGet(jakarta.servlet.http.HttpServletRequest request,
                            jakarta.servlet.http.HttpServletResponse response) throws IOException {
                        response.getWriter().write("fast");
                    }
                })
                .withProbeHandler("/$/probe", new org.glassfish.grizzly.http.server.HttpHandler() {
                    @Override public void service(org.glassfish.grizzly.http.server.Request request,
                            org.glassfish.grizzly.http.server.Response response) throws Exception {
                        response.setContentType("text/plain");
                        response.getWriter().write("OK");
                    }
                }).build();
             var http = java.net.http.HttpClient.newHttpClient()) {
            server.start();
            java.util.function.Function<String, java.net.http.HttpRequest> get = path ->
                    java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.getBaseUri() + path.substring(1)))
                            .timeout(java.time.Duration.ofSeconds(2)).GET().build();
            // Before saturation everything answers, the probe through its own handler
            Assert.assertEquals(http.send(get.apply("/$/probe"), java.net.http.HttpResponse.BodyHandlers.ofString()).body(), "OK");
            Assert.assertEquals(http.send(get.apply("/fast"), java.net.http.HttpResponse.BodyHandlers.ofString()).body(), "fast");

            // Occupy both worker threads
            var slow = new java.util.ArrayList<java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>>();
            for (int i = 0; i < 2; i++) {
                slow.add(http.sendAsync(java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.getBaseUri() + "slow"))
                                                .timeout(java.time.Duration.ofSeconds(30)).GET().build(),
                                        java.net.http.HttpResponse.BodyHandlers.ofString()));
            }
            Assert.assertTrue(busy.await(10, java.util.concurrent.TimeUnit.SECONDS), "Slow requests did not occupy the workers");
            try {
                // The probe still answers promptly...
                long start = System.nanoTime();
                var probe = http.send(get.apply("/$/probe"), java.net.http.HttpResponse.BodyHandlers.ofString());
                Assert.assertEquals(probe.statusCode(), 200);
                Assert.assertEquals(probe.body(), "OK");
                Assert.assertTrue(System.nanoTime() - start < java.time.Duration.ofSeconds(1).toNanos());
                // ...while a servlet request waits for a worker, proving servlets still run on the worker pool
                Assert.assertThrows(java.net.http.HttpTimeoutException.class,
                                    () -> http.send(get.apply("/fast"), java.net.http.HttpResponse.BodyHandlers.ofString()));
            } finally {
                release.countDown();
            }
            for (var future : slow) {
                Assert.assertEquals(future.get(30, java.util.concurrent.TimeUnit.SECONDS).body(), "slow");
            }
        }
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void probeHandlerRequiresAnExactPath() {
        ServerBuilder.create().withProbeHandler("/health/*", new org.glassfish.grizzly.http.server.HttpHandler() {
            @Override public void service(org.glassfish.grizzly.http.server.Request request,
                    org.glassfish.grizzly.http.server.Response response) {
            }
        });
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void probeHandlerRejectsTrailingSlash() {
        ServerBuilder.create().withProbeHandler("/$/ready/", new org.glassfish.grizzly.http.server.HttpHandler() {
            @Override public void service(org.glassfish.grizzly.http.server.Request request,
                    org.glassfish.grizzly.http.server.Response response) {
            }
        });
    }

    @Test
    public void selectorThreadsNeverExceedMaxThreads() {
        Assert.assertEquals(ServerBuilder.selectorThreads(1), 1);
        Assert.assertTrue(ServerBuilder.selectorThreads(3) <= 3);
        Assert.assertEquals(ServerBuilder.selectorThreads(10_000), Runtime.getRuntime().availableProcessors());
        Assert.assertEquals(ServerBuilder.selectorThreads(0), 1);
    }

    @Test
    public void probeHandlerUnderNonRootContextAnswersOnIoThread() throws Exception {
        java.util.concurrent.atomic.AtomicReference<String> probeThread = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> servletThread = new java.util.concurrent.atomic.AtomicReference<>();
        try (Server server = ServerBuilder.create().application(MockApplication.class).port(0)
                .hostname("127.0.0.1").displayName("Probe context test").contextPath("/api").withMaxThreads(2)
                .withServlet("/work", new jakarta.servlet.http.HttpServlet() {
                    @Override protected void doGet(jakarta.servlet.http.HttpServletRequest request,
                            jakarta.servlet.http.HttpServletResponse response) throws IOException {
                        servletThread.set(Thread.currentThread().getName());
                        response.getWriter().write("work");
                    }
                })
                .withProbeHandler("/api/$/ready", new org.glassfish.grizzly.http.server.HttpHandler() {
                    @Override public void service(org.glassfish.grizzly.http.server.Request request,
                            org.glassfish.grizzly.http.server.Response response) throws Exception {
                        probeThread.set(Thread.currentThread().getName());
                        response.setContentType("text/plain");
                        response.getWriter().write("READY");
                    }
                })
                .withProbeHandler("/healthz", new org.glassfish.grizzly.http.server.HttpHandler() {
                    @Override public void service(org.glassfish.grizzly.http.server.Request request,
                            org.glassfish.grizzly.http.server.Response response) throws Exception {
                        response.setContentType("text/plain");
                        response.getWriter().write("HEALTHY");
                    }
                }).build();
             var http = java.net.http.HttpClient.newHttpClient()) {
            server.start();
            String root = "http://127.0.0.1:" + server.getPort();
            java.util.function.Function<String, String> get = path -> {
                try {
                    var response = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(root + path))
                                                     .timeout(java.time.Duration.ofSeconds(5)).GET().build(),
                                             java.net.http.HttpResponse.BodyHandlers.ofString());
                    Assert.assertEquals(response.statusCode(), 200, path);
                    return response.body();
                } catch (IOException | InterruptedException e) {
                    throw new RuntimeException(e);
                }
            };
            Assert.assertEquals(get.apply("/api/$/ready"), "READY");
            Assert.assertEquals(get.apply("/healthz"), "HEALTHY");
            Assert.assertEquals(get.apply("/api/work"), "work");
            // The probe ran on an I/O thread, not in the worker pool the servlet ran in
            String workerPool = servletThread.get().replaceAll("\\(\\d+\\)$", "");
            Assert.assertFalse(probeThread.get().startsWith(workerPool),
                               "Probe ran on " + probeThread.get() + ", servlet on " + servletThread.get());
        }
    }
}
