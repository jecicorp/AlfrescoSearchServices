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
package org.alfresco.indexing.tracker;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Semaphore;

import org.alfresco.indexing.server.InformationServer;
import org.alfresco.indexing.server.solrj.SolrJInformationServer;
import org.alfresco.solr.TrackerState;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.common.params.UpdateParams;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

/**
 * The CommitTracker commits only when the core holds something a commit would persist or reveal.
 */
public class CommitTrackerIdleTest
{
    private static final String CORE = "alfresco";
    private static final long SEARCHER_INTERVAL = 120_000L;

    private final MetadataTracker metadataTracker = mock(MetadataTracker.class);
    private final AclTracker aclTracker = mock(AclTracker.class);
    private final ContentTracker contentTracker = mock(ContentTracker.class);
    private final long start = System.currentTimeMillis();
    private long now = start;

    @Before
    public void setUp()
    {
        when(metadataTracker.getWriteLock()).thenReturn(new Semaphore(1));
        when(aclTracker.getWriteLock()).thenReturn(new Semaphore(1));
        when(contentTracker.getWriteLock()).thenReturn(new Semaphore(1));
        when(metadataTracker.isEnabled()).thenReturn(true);
        when(aclTracker.isEnabled()).thenReturn(true);
        TrackerState state = new TrackerState();
        state.setLastTxIdOnServer(42L);
        state.setLastTxCommitTimeOnServer(1_000L);
        when(metadataTracker.getTrackerState()).thenReturn(state);
    }

    @Test
    public void anIdleCycleDoesNotCommit() throws Throwable
    {
        InformationServer infoSrv = mock(InformationServer.class);
        CommitTracker tracker = tracker(infoSrv);

        track(tracker, 10_000L);

        verify(infoSrv, never()).commit(anyBoolean());
        verify(infoSrv, never()).updateTrackerState(anyLong(), anyLong());
    }

    @Test
    public void aCycleAfterAWriteCommits() throws Throwable
    {
        InformationServer infoSrv = mock(InformationServer.class);
        when(infoSrv.isIndexModified()).thenReturn(true);
        CommitTracker tracker = tracker(infoSrv);

        track(tracker, 10_000L);

        verify(infoSrv).commit(false);
    }

    @Test
    public void aPendingSearcherIsOpenedOnceItsIntervalElapses() throws Throwable
    {
        InformationServer infoSrv = mock(InformationServer.class);
        when(infoSrv.isSearcherPending()).thenReturn(true);
        CommitTracker tracker = tracker(infoSrv);

        track(tracker, 10_000L);
        verify(infoSrv, never()).commit(anyBoolean());

        track(tracker, SEARCHER_INTERVAL + 10_000L);
        verify(infoSrv).commit(true);
    }

    @Test
    public void maintenanceAlwaysCommits() throws Throwable
    {
        when(metadataTracker.hasMaintenance()).thenReturn(true);
        InformationServer infoSrv = mock(InformationServer.class);
        CommitTracker tracker = tracker(infoSrv);

        track(tracker, 1L);

        verify(metadataTracker).maintenance();
        verify(infoSrv).commit(false);
    }

    @Test
    public void aWriteCommittedWithoutASearcherBecomesVisibleWithNoFurtherWrite() throws Throwable
    {
        SolrClient solrClient = mock(SolrClient.class);
        SolrJInformationServer infoSrv = new SolrJInformationServer(solrClient, CORE, new Properties(), null);
        CommitTracker tracker = tracker(infoSrv);

        track(tracker, 10_000L);
        track(tracker, 20_000L);
        track(tracker, SEARCHER_INTERVAL + 20_000L);
        track(tracker, 3 * SEARCHER_INTERVAL);

        assertEquals(List.of("false", "true"), openSearcherOfEachCommit(solrClient));
    }

    private void track(CommitTracker tracker, long elapsed) throws Throwable
    {
        now = start + elapsed;
        tracker.doTrack("IT #" + elapsed);
    }

    private CommitTracker tracker(InformationServer infoSrv)
    {
        Properties properties = new Properties();
        properties.setProperty("alfresco.commitInterval", "5000");
        properties.setProperty("alfresco.newSearcherInterval", Long.toString(SEARCHER_INTERVAL));
        CommitTracker tracker = new CommitTracker(properties, null, CORE, infoSrv,
                List.of(metadataTracker, aclTracker, contentTracker));
        tracker.setClock(() -> now);
        return tracker;
    }

    @SuppressWarnings("rawtypes")
    private static List<String> openSearcherOfEachCommit(SolrClient solrClient) throws Exception
    {
        ArgumentCaptor<SolrRequest> requests = ArgumentCaptor.forClass(SolrRequest.class);
        verify(solrClient, atLeast(0)).request(requests.capture(), eq(CORE));
        List<String> openSearcher = new ArrayList<>();
        for (SolrRequest request : requests.getAllValues())
        {
            if ("true".equals(request.getParams().get(UpdateParams.COMMIT)))
            {
                openSearcher.add(request.getParams().get(UpdateParams.OPEN_SEARCHER));
            }
        }
        return openSearcher;
    }
}
