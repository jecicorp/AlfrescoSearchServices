/*-
 * #%L
 * Pristy Indexing Trackers
 * %%
 * Copyright (C) 2026 Jeci SARL - https://jeci.fr
 * %%
 * This file is part of the Pristy software, developed by Jeci SARL.
 * 
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 * 
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 * #L%
 */
package org.alfresco.indexing.config;

import static org.junit.Assert.assertEquals;

import java.util.Map;

import org.junit.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * Unit tests for the per-core overrides of {@link TrackerProperties}.
 */
public class TrackerPropertiesCoreOverrideTest
{
    @Test
    public void anEnvironmentOverrideReachesACoreWhoseNameHasDashes()
    {
        TrackerProperties properties = bindEnvironment(Map.of(
                "ALFRESCO_TRACKER_CORES_ALFRESCO20261130_COMMIT_INTERVAL", "99000"));

        assertEquals(99000L, properties.resolvedCore("alfresco-2026-11-30").getCommitInterval());
    }

    @Test
    public void anExactKeyStillWins()
    {
        TrackerProperties properties = new TrackerProperties();
        TrackerProperties.CoreConfig exact = new TrackerProperties.CoreConfig();
        exact.setCommitInterval(1000L);
        TrackerProperties.CoreConfig relaxed = new TrackerProperties.CoreConfig();
        relaxed.setCommitInterval(2000L);
        properties.setCores(Map.of("alfresco-2026-11-30", exact, "alfresco20261130", relaxed));

        assertEquals(1000L, properties.resolvedCore("alfresco-2026-11-30").getCommitInterval());
    }

    private static TrackerProperties bindEnvironment(Map<String, Object> variables)
    {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("alfresco.tracker", TrackerProperties.class);
    }
}
