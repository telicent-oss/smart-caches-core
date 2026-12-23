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

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.*;

/** A separate JVM must exit naturally: Surefire's forced fork exit would hide leaked non-daemon shutdown threads. */
public class TestServerShutdown {
    @Test public void forcedShutdownDoesNotKeepTheJvmAlive() throws Exception { runChild("forced"); }
    @Test public void gracefulShutdownDrainsRequestsAndExits() throws Exception { runChild("graceful"); }

    private static void runChild(String mode) throws Exception {
        Path log = Files.createTempFile("core-http-shutdown-", ".log");
        Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                TestServerShutdown.class.getName(), mode).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            boolean exited = child.waitFor(15, TimeUnit.SECONDS);
            Assert.assertTrue(exited, "Shutdown left the JVM alive: " + Files.readString(log));
            Assert.assertEquals(child.exitValue(), 0, Files.readString(log));
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                child.waitFor(5, TimeUnit.SECONDS);
            }
            Files.deleteIfExists(log);
        }
    }

    public static void main(String[] args) throws Exception {
        boolean forced = args[0].equals("forced");
        // Repeat in the same JVM to exercise the embedded-server use case.
        for (int i = 0; i < 2; i++) exerciseShutdown(forced);
    }

    private static void exerciseShutdown(boolean forced) throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        HttpServlet servlet = new HttpServlet() {
            @Override protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                entered.countDown();
                try {
                    // A forced transport shutdown cannot assume that application code honours interruption.
                    while (release.getCount() > 0) {
                        try { release.await(); } catch (InterruptedException ignored) { }
                    }
                    response.getWriter().write("done");
                } finally { finished.countDown(); }
            }
        };
        try (var client = HttpClient.newHttpClient();
             var server = ServerBuilder.create().application(MockApplication.class).hostname("127.0.0.1").port(0)
                     .displayName("Shutdown regression").rootContextPath().withMaxThreads(2)
                     .withServlet("/hold", servlet).build()) {
            server.start();
            var response = client.sendAsync(HttpRequest.newBuilder(URI.create(server.getBaseUri() + "hold"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            Assert.assertTrue(entered.await(5, TimeUnit.SECONDS), "Request did not enter the handler");
            if (!forced) {
                CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS).execute(release::countDown);
            }
            try {
                server.stop(forced ? 100 : 5000, TimeUnit.MILLISECONDS);
                if (forced) {
                    Assert.assertEquals(finished.getCount(), 1L, "The handler should outlive the grace period");
                } else {
                    Assert.assertTrue(finished.await(1, TimeUnit.SECONDS));
                    Assert.assertEquals(response.get(5, TimeUnit.SECONDS).body(), "done");
                }
            } finally {
                release.countDown();
                Assert.assertTrue(finished.await(5, TimeUnit.SECONDS));
                response.cancel(true);
            }
        }
    }
}
