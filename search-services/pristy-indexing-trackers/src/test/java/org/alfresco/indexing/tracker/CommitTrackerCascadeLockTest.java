/*-
 * #%L
 * Alfresco Indexing Trackers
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
package org.alfresco.indexing.tracker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Semaphore;

import org.alfresco.indexing.server.InformationServer;
import org.alfresco.solr.TrackerState;
import org.junit.Before;
import org.junit.Test;

/**
 * The CommitTracker and the CascadeTracker never open a searcher on the same core at the same time.
 */
public class CommitTrackerCascadeLockTest
{
    private static final String CORE = "alfresco";

    private final InformationServer infoSrv = mock(InformationServer.class);
    private final MetadataTracker metadataTracker = mock(MetadataTracker.class);
    private final AclTracker aclTracker = mock(AclTracker.class);
    private final ContentTracker contentTracker = mock(ContentTracker.class);
    private final CascadeTracker cascadeTracker = mock(CascadeTracker.class);
    private final Semaphore cascadeLock = new Semaphore(1);

    @Before
    public void setUp()
    {
        when(metadataTracker.getWriteLock()).thenReturn(new Semaphore(1));
        when(aclTracker.getWriteLock()).thenReturn(new Semaphore(1));
        when(contentTracker.getWriteLock()).thenReturn(new Semaphore(1));
        when(cascadeTracker.getWriteLock()).thenReturn(cascadeLock);
        when(metadataTracker.isEnabled()).thenReturn(true);
        when(aclTracker.isEnabled()).thenReturn(true);
        when(metadataTracker.getTrackerState()).thenReturn(new TrackerState());
        when(infoSrv.isIndexModified()).thenReturn(true);
    }

    @Test
    public void theCommitHoldsTheCascadeLock() throws Throwable
    {
        List<Integer> permitsDuringCommit = new ArrayList<>();
        when(infoSrv.commit(anyBoolean())).thenAnswer(invocation -> {
            permitsDuringCommit.add(cascadeLock.availablePermits());
            return true;
        });

        tracker(List.of(metadataTracker, aclTracker, contentTracker, cascadeTracker)).doTrack("IT #1");

        assertEquals(List.of(0), permitsDuringCommit);
        assertEquals(1, cascadeLock.availablePermits());
    }

    @Test
    public void theCascadeLockIsReleasedWhenTheCommitFails() throws Throwable
    {
        when(infoSrv.commit(anyBoolean())).thenThrow(new IOException("Solr down"));
        CommitTracker tracker = tracker(List.of(metadataTracker, aclTracker, contentTracker, cascadeTracker));

        assertThrows(IOException.class, () -> tracker.doTrack("IT #1"));
        assertEquals(1, cascadeLock.availablePermits());
    }

    @Test(timeout = 5000)
    public void aRollbackStillTakesTheCascadeLock() throws Throwable
    {
        when(metadataTracker.getRollback()).thenReturn(true);

        tracker(List.of(metadataTracker, aclTracker, contentTracker, cascadeTracker)).doTrack("IT #1");

        verify(infoSrv).rollback();
        verify(infoSrv, never()).commit(anyBoolean());
        assertEquals(1, cascadeLock.availablePermits());
    }

    @Test
    public void withoutCascadeTrackingTheCommitStillHappens() throws Throwable
    {
        tracker(List.of(metadataTracker, aclTracker, contentTracker)).doTrack("IT #1");

        verify(infoSrv).commit(anyBoolean());
    }

    private CommitTracker tracker(List<Tracker> trackers)
    {
        Properties properties = new Properties();
        properties.setProperty("alfresco.commitInterval", "-1");
        return new CommitTracker(properties, null, CORE, infoSrv, trackers);
    }
}
