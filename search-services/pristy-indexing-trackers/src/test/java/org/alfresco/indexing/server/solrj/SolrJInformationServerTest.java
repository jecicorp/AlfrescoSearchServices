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
package org.alfresco.indexing.server.solrj;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import org.alfresco.model.ContentModel;
import org.alfresco.solr.client.ContentPropertyValue;
import org.alfresco.solr.client.Node;
import org.alfresco.solr.client.NodeMetaData;
import org.alfresco.solr.client.NodeMetaDataParameters;
import org.alfresco.solr.client.SOLRAPIClient;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrDocumentList;
import org.apache.solr.common.SolrInputDocument;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class SolrJInformationServerTest
{
    @Test
    public void transformContentFalseIndexesContentAsAlreadyInSync() throws Exception
    {
        SolrInputDocument doc = indexContentNode("false");

        assertEquals(SolrDocumentMapper.CONTENT_UPDATED_MARKER,
                doc.getFieldValue(SolrDocumentMapper.FIELD_LAST_INCOMING_CONTENT_VERSION_ID));
        assertEquals("Clean", doc.getFieldValue(SolrDocumentMapper.FIELD_FTSSTATUS));
    }

    @Test
    public void transformContentTrueLeavesContentToTheContentTracker() throws Exception
    {
        SolrInputDocument doc = indexContentNode("true");

        assertEquals("Dirty", doc.getFieldValue(SolrDocumentMapper.FIELD_FTSSTATUS));
    }

    private static SolrInputDocument indexContentNode(String transformContent) throws Exception
    {
        SolrClient solrClient = mock(SolrClient.class);
        NodeMetaData metadata = new NodeMetaData();
        metadata.setId(7L);
        metadata.setTxnId(1L);
        metadata.setProperties(Map.of(ContentModel.PROP_CONTENT,
                new ContentPropertyValue(Locale.ENGLISH, 12L, "UTF-8", "application/pdf", 1L)));
        SOLRAPIClient repositoryClient = mock(SOLRAPIClient.class);
        when(repositoryClient.getNodesMetaData(any(NodeMetaDataParameters.class)))
                .thenReturn(Collections.singletonList(metadata));

        Properties props = new Properties();
        props.setProperty("alfresco.index.transformContent", transformContent);
        SolrJInformationServer server = new SolrJInformationServer(
                solrClient, "alfresco", props, null, repositoryClient, null);

        Node node = new Node();
        node.setId(7L);
        node.setTxnId(1L);
        node.setStatus(Node.SolrApiNodeStatus.UPDATED);
        server.indexNode(node, true);

        ArgumentCaptor<SolrInputDocument> captor = ArgumentCaptor.forClass(SolrInputDocument.class);
        verify(solrClient).add(eq("alfresco"), captor.capture());
        return captor.getValue();
    }

    @Test
    public void anUnchangedTrackerStateIsNotRewritten() throws Exception
    {
        SolrClient solrClient = mock(SolrClient.class);
        SolrJInformationServer server = new SolrJInformationServer(solrClient, "alfresco", new Properties(), null);

        server.updateTrackerState(42L, 1_000L);
        server.updateTrackerState(42L, 1_000L);

        verify(solrClient, times(1)).add(eq("alfresco"), any(SolrInputDocument.class));
    }

    @Test
    public void aChangedTrackerStateIsWritten() throws Exception
    {
        SolrClient solrClient = mock(SolrClient.class);
        SolrJInformationServer server = new SolrJInformationServer(solrClient, "alfresco", new Properties(), null);

        server.updateTrackerState(42L, 1_000L);
        server.updateTrackerState(43L, 2_000L);

        verify(solrClient, times(2)).add(eq("alfresco"), any(SolrInputDocument.class));
    }

    @Test
    public void aRollbackForgetsTheTrackerStateWritten() throws Exception
    {
        SolrClient solrClient = mock(SolrClient.class);
        SolrJInformationServer server = new SolrJInformationServer(solrClient, "alfresco", new Properties(), null);

        server.updateTrackerState(42L, 1_000L);
        server.rollback();
        server.updateTrackerState(42L, 1_000L);

        verify(solrClient, times(2)).add(eq("alfresco"), any(SolrInputDocument.class));
    }

    @Test
    public void theIndexStartsModifiedAndACommitClearsIt() throws Exception
    {
        SolrJInformationServer server = new SolrJInformationServer(mock(SolrClient.class), "alfresco",
                new Properties(), null);
        assertTrue(server.isIndexModified());

        server.commit(true);

        assertFalse(server.isIndexModified());
        assertFalse(server.isSearcherPending());
    }

    @Test
    public void aWriteModifiesTheIndex() throws Exception
    {
        SolrJInformationServer server = new SolrJInformationServer(mock(SolrClient.class), "alfresco",
                new Properties(), null);
        server.commit(true);

        server.deleteByNodeId(7L);

        assertTrue(server.isIndexModified());
    }

    @Test
    public void aCommitWithoutSearcherLeavesTheSearcherPendingUntilOneOpens() throws Exception
    {
        SolrJInformationServer server = new SolrJInformationServer(mock(SolrClient.class), "alfresco",
                new Properties(), null);

        server.commit(false);
        assertTrue(server.isSearcherPending());

        server.commit(true);
        assertFalse(server.isSearcherPending());
    }

    @Test
    public void aCommitOfNothingLeavesNoSearcherPending() throws Exception
    {
        SolrJInformationServer server = new SolrJInformationServer(mock(SolrClient.class), "alfresco",
                new Properties(), null);
        server.commit(true);

        server.commit(false);

        assertFalse(server.isSearcherPending());
    }

    @Test
    public void aFailedCommitKeepsTheIndexModified() throws Exception
    {
        SolrClient solrClient = mock(SolrClient.class);
        when(solrClient.request(any(SolrRequest.class), eq("alfresco")))
                .thenThrow(new SolrServerException("Solr down"));
        SolrJInformationServer server = new SolrJInformationServer(solrClient, "alfresco", new Properties(), null);

        assertThrows(IOException.class, () -> server.commit(true));

        assertTrue(server.isIndexModified());
    }

    @Test
    public void aWriteMadeOutsideTheIndexingServiceCanBeRecorded() throws Exception
    {
        SolrJInformationServer server = new SolrJInformationServer(mock(SolrClient.class), "alfresco",
                new Properties(), null);
        server.commit(true);

        server.markIndexModified();

        assertTrue(server.isIndexModified());
    }

    /**
     * The repository's {@code api/solr/metadata} webscript returns an empty node
     * list for a fromNodeId/toNodeId range when {@code maxResults} is absent.
     * Upstream {@code SolrInformationServer.getCascadeNodes} always set
     * {@code maxResults=1}; omitting it silently breaks cascade re-indexing.
     */
    @Test
    public void getCascadeNodesSendsMaxResultsOne() throws Exception
    {
        // Solr returns one cascade-flagged node id (DBID 1939)
        SolrClient solrClient = mock(SolrClient.class);
        SolrDocumentList docs = new SolrDocumentList();
        SolrDocument doc = new SolrDocument();
        doc.addField("DBID", 1939L);
        docs.add(doc);
        docs.setNumFound(1);
        QueryResponse response = mock(QueryResponse.class);
        when(response.getResults()).thenReturn(docs);
        when(solrClient.query(anyString(), any(SolrQuery.class))).thenReturn(response);

        SOLRAPIClient repositoryClient = mock(SOLRAPIClient.class);
        when(repositoryClient.getNodesMetaData(any(NodeMetaDataParameters.class)))
                .thenReturn(Collections.singletonList(new NodeMetaData()));

        SolrJInformationServer server = new SolrJInformationServer(
                solrClient, "alfresco", new Properties(), null, repositoryClient, null);

        List<NodeMetaData> result = server.getCascadeNodes(Collections.singletonList(99L));

        assertEquals(1, result.size());

        ArgumentCaptor<NodeMetaDataParameters> captor = ArgumentCaptor.forClass(NodeMetaDataParameters.class);
        verify(repositoryClient).getNodesMetaData(captor.capture());
        NodeMetaDataParameters nmdp = captor.getValue();
        assertEquals(Long.valueOf(1939L), nmdp.getFromNodeId());
        assertEquals(Long.valueOf(1939L), nmdp.getToNodeId());
        assertTrue("maxResults must be set — the repo metadata webscript returns "
                        + "an empty list for node ranges without it",
                nmdp.getMaxResults().isPresent());
        assertEquals(1, nmdp.getMaxResults().getAsInt());
    }
}
