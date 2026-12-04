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

import org.glassfish.grizzly.filterchain.*;
import org.glassfish.grizzly.http.*;
import org.glassfish.grizzly.http.server.AddOn;
import org.glassfish.grizzly.http.server.NetworkListener;

/** Declines h2c upgrade offers before decoding their HTTP/1.1 request bodies. */
final class Http1OnlyAddOn implements AddOn {
    @Override
    public void setup(NetworkListener listener, FilterChainBuilder chain) {
        int codec = chain.indexOfType(HttpServerFilter.class);
        if (codec < 0) throw new IllegalStateException("HTTP codec not configured");
        chain.add(codec + 1, new BaseFilter() {
            @Override
            public NextAction handleEvent(FilterChainContext context, FilterChainEvent event) throws java.io.IOException {
                if (event instanceof HttpEvents.IncomingHttpUpgradeEvent upgrade
                        && "h2c".equalsIgnoreCase(upgrade.getHttpHeader().getUpgrade())) {
                    // This server does not install an HTTP/2 handler. Without declining the upgrade,
                    // Grizzly treats the remaining bytes as opaque upgrade data and servlet reads stall.
                    upgrade.getHttpHeader().setUpgrade(null);
                    upgrade.getHttpHeader().setIgnoreContentModifiers(false);
                    upgrade.getHttpHeader().getHeaders().removeHeader("Upgrade");
                    upgrade.getHttpHeader().getHeaders().removeHeader("HTTP2-Settings");
                    return context.getStopAction();
                }
                return context.getInvokeAction();
            }
        });
    }
}
