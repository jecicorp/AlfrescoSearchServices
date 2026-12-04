/*-
 * #%L
 * Pristy Solr Search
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
package org.apache.solr.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Unit tests for {@link CoreDescriptorDecorator}.
 */
public class CoreDescriptorDecoratorTest
{
    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @After
    public void clearSystemProperty()
    {
        System.clearProperty("alfresco.baseUrl");
    }

    @Test
    public void aMissingPropertyDoesNotStopTheOthersFromBeingSubstituted() throws Exception
    {
        Path instanceDir = folder.newFolder("alfresco").toPath();
        Files.createDirectories(instanceDir.resolve("conf"));
        Files.writeString(instanceDir.resolve("conf/solrcore.properties"),
                "alfresco.port=8080\nalfresco.topTermSpanRewriteLimit=500\n");
        System.setProperty("alfresco.baseUrl", "/pristy");
        CoreDescriptor descriptor = new CoreDescriptor("alfresco", instanceDir, Map.of(), new Properties(), null);

        Properties properties = new CoreDescriptorDecorator(descriptor).getProperties();

        assertFalse(properties.containsKey("alfresco.host"));
        assertEquals("8080", properties.getProperty("alfresco.port"));
        assertEquals("/pristy", properties.getProperty("alfresco.baseUrl"));
        assertEquals("500", properties.getProperty("alfresco.topTermSpanRewriteLimit"));
    }
}
