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

import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.servlet.WebappContext;

import java.io.IOException;
import java.net.URI;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * A wrapper that encapsulates a Jersey Grizzly 2 embedded Java web server with a single JAX-RS web application deployed
 * upon it.  See {@link ServerBuilder} for building an instance.
 */
// java:S1700 - field name matches the class name deliberately
@SuppressWarnings("java:S1700")
public class Server implements AutoCloseable {

    private final HttpServer server;
    private final WebappContext webapp;
    private final URI baseUri;
    private volatile int boundPort;
    private final URI localhostUri;

    private final String displayName;

    /**
     * Package private constructor, build an instance via {@link ServerBuilder#create()}
     *
     * @param server      HTTP Server
     * @param baseUri     Base URI at which the server will be listening
     * @param webapp      Web application context
     * @param displayName Display name for the application
     */
    Server(HttpServer server, URI baseUri, WebappContext webapp, String displayName) {
        this.server = server;
        this.webapp = webapp;
        this.baseUri = baseUri;
        this.boundPort = baseUri.getPort();
        this.displayName = displayName;

        if (Objects.equals(this.baseUri.getHost(), ServerBuilder.DEFAULT_HOSTNAME)) {
            this.localhostUri = URI.create(String.format("%s://localhost:%d", this.baseUri.getScheme(), this.baseUri.getPort()));
        } else {
            this.localhostUri = null;
        }
    }

    /** Servlet context shared by the JAX-RS application and explicitly mounted servlets. */
    public jakarta.servlet.ServletContext getServletContext() {
        return this.webapp;
    }

    /**
     * Gets whether the server is currently running
     *
     * @return True if currently running, false otherwise
     */
    public boolean isRunning() {
        return this.server.isStarted();
    }

    /**
     * Starts the server
     *
     * @throws IOException           Thrown if the server cannot be started
     * @throws IllegalStateException Thrown if the server is already started
     */
    public void start() throws IOException {
        if (server.isStarted()) {
            throw new IllegalStateException("Server already running");
        }
        server.start();
        this.boundPort = this.server.getListeners().iterator().next().getPort();
        this.webapp.deploy(server);
    }

    /**
     * Stops the server, allowing 10 seconds for it to gracefully terminate
     *
     * @throws IOException Thrown if there is a problem stopping the server
     */
    public void stop() throws IOException {
        this.stop(10, TimeUnit.SECONDS);
    }

    /**
     * Stops the server with a configurable graceful termination period
     *
     * @param gracePeriod Grace period
     * @param unit        Time unit for the grace period
     * @throws IOException Thrown if there is a problem stopping the server
     */
    public void stop(long gracePeriod, TimeUnit unit) throws IOException {
        if (!server.isStarted()) {
            // Appears to be a bug in Grizzly 2 that unless you call shutdownNow() it never actually reaches a fully
            // stopped state so the above if statement always succeeds
            // https://github.com/eclipse-ee4j/grizzly/issues/2158
            throw new IllegalStateException("Server not running");
        }
        try {
            GracefulServerShutdown.stop(this.server, gracePeriod, unit);
        } finally {
            this.webapp.undeploy();
        }
    }

    /**
     * Shuts the server down immediately, ignoring any potential errors that may occur as a result
     */
    public void shutdownNow() {
        this.server.shutdownNow();
    }

    /**
     * Gets the display name of the web application deployed on this server instance
     *
     * @return Display Name
     */
    public String getDisplayName() {
        return this.displayName;
    }

    /**
     * Gets the hostname/IP address upon which this server is listening
     *
     * @return Hostname/IP address
     */
    public String getHostname() {
        return this.baseUri.getHost();
    }

    /**
     * Gets the port number upon which this server is listening
     *
     * @return Port number
     */
    public int getPort() {
        return this.boundPort;
    }

    /**
     * Gets the Base URI against which requests to the web application should be made
     *
     * @return Base URI
     */
    public String getBaseUri() {
        String host = this.localhostUri != null ? this.localhostUri.getHost() : this.baseUri.getHost();
        String base = this.baseUri.getScheme() + "://" + host + ":" + getPort();
        return base + this.webapp.getContextPath();
    }

    /**
     * Closes the server which causes it to be shutdown if it was still running
     */
    @Override
    public void close() {
        if (this.server.isStarted()) {
            this.server.shutdownNow();
        }
    }
}
