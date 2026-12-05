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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

import org.alfresco.repo.dictionary.DictionaryComponent;
import org.alfresco.service.cmr.dictionary.AspectDefinition;
import org.alfresco.service.cmr.dictionary.TypeDefinition;
import org.alfresco.service.namespace.QName;
import org.alfresco.solr.client.AclChangeSet;
import org.alfresco.solr.client.AclReaders;
import org.alfresco.model.ContentModel;
import org.alfresco.solr.client.ContentPropertyValue;
import org.alfresco.solr.client.Node;
import org.alfresco.solr.client.NodeMetaData;
import org.alfresco.solr.client.StringPropertyValue;
import org.alfresco.solr.client.NodeMetaDataParameters;
import org.alfresco.solr.client.PropertyValue;
import org.alfresco.solr.client.SOLRAPIClient;
import org.alfresco.solr.tracker.TrackerStats;
import org.alfresco.solr.client.SOLRAPIClient.GetTextContentResponse;
import org.alfresco.solr.client.SOLRAPIClient.SolrApiContentStatus;
import org.alfresco.solr.client.TenantDbId;
import org.alfresco.solr.client.Transaction;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.SolrInputDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles indexing (add/update/delete) operations via SolrJ.
 *
 * <p>Deletion methods use {@link SolrClient#deleteByQuery(String, String)} with
 * the same field-based query strings as {@code SolrInformationServer}.</p>
 *
 * <p>Indexing methods use {@link SolrDocumentMapper} to build
 * {@link SolrInputDocument} instances, then send them via
 * {@link SolrClient#add(String, SolrInputDocument)}.</p>
 */
public class SolrJIndexingService
{
    private static final Logger LOGGER = LoggerFactory.getLogger(SolrJIndexingService.class);

    /** Special document ID for the index cap state document. */
    static final String INDEX_CAP_ID = "TRACKER!STATE!CAP";

    /** Document type for state documents (cap, tracker state, etc.). */
    static final String DOC_TYPE_STATE = "State";

    /** Status Solr answers with for a document it will never accept. */
    private static final int SOLR_REJECTED_DOCUMENT = 400;

    /** Maximum content size to read from the repository (10 MB). */
    private static final long DEFAULT_CONTENT_STREAM_LIMIT = 10L * 1024 * 1024;

    private final SolrClient solrClient;
    private final String collection;
    private final SolrDocumentMapper documentMapper;
    private final SOLRAPIClient repositoryClient;
    private final SolrJQueryService queryService;
    private final LocalDictionaryService dictionaryService;
    private long contentStreamLimit = DEFAULT_CONTENT_STREAM_LIMIT;
    private TrackerStats trackerStats;
    private boolean recordUnindexedNodes = true;
    private ContentLanguageDetector contentLanguageDetector;
    private final AtomicBoolean indexModified = new AtomicBoolean(true);
    private volatile TrackerStateValues lastTrackerState;

    public SolrJIndexingService(SolrClient solrClient, String collection)
    {
        this(solrClient, collection, new SolrDocumentMapper(), null);
    }

    public SolrJIndexingService(SolrClient solrClient, String collection, SolrDocumentMapper documentMapper)
    {
        this(solrClient, collection, documentMapper, null);
    }

    public SolrJIndexingService(SolrClient solrClient, String collection,
                                SolrDocumentMapper documentMapper, SOLRAPIClient repositoryClient)
    {
        this(solrClient, collection, documentMapper, repositoryClient, null, null);
    }

    public SolrJIndexingService(SolrClient solrClient, String collection,
                                SolrDocumentMapper documentMapper, SOLRAPIClient repositoryClient,
                                SolrJQueryService queryService, LocalDictionaryService dictionaryService)
    {
        this.solrClient = solrClient;
        this.collection = collection;
        this.documentMapper = documentMapper;
        this.repositoryClient = repositoryClient;
        this.queryService = queryService;
        this.dictionaryService = dictionaryService;
    }

    /**
     * Sets the statistics collector fed with the per-node indexing time reported by
     * {@code SUMMARY} as {@code MeanNodeIndexTimeMs}. Timing is skipped when unset.
     */
    public void setTrackerStats(TrackerStats trackerStats)
    {
        this.trackerStats = trackerStats;
    }

    /**
     * Whether a node carrying {@code cm:isIndexed=false} leaves an {@code UnindexedNode}
     * document behind. When false the node leaves no trace at all, and the index status API
     * cannot tell a deliberate exclusion from a missing node.
     */
    public void setRecordUnindexedNodes(boolean recordUnindexedNodes)
    {
        this.recordUnindexedNodes = recordUnindexedNodes;
    }

    /**
     * Sets the detector that picks the analysis language of extracted content from its text.
     * When unset, or when it detects nothing, the locale declared on the content is used.
     */
    public void setContentLanguageDetector(ContentLanguageDetector contentLanguageDetector)
    {
        this.contentLanguageDetector = contentLanguageDetector;
    }

    /** @return whether a write reached the index since the last call to {@link #takeIndexModified()} */
    public boolean isIndexModified()
    {
        return indexModified.get();
    }

    /**
     * Lowers the modified flag ahead of a commit.
     *
     * @return whether it was raised, to be given back to {@link #restoreIndexModified(boolean)} if the commit fails
     */
    public boolean takeIndexModified()
    {
        return indexModified.getAndSet(false);
    }

    /** Raises the modified flag again when {@code modified} is true. */
    public void restoreIndexModified(boolean modified)
    {
        if (modified)
        {
            indexModified.set(true);
        }
    }

    /** Raises the modified flag, for a write made to this core outside this service. */
    public void markIndexModified()
    {
        indexModified.set(true);
    }

    /** Forgets the last tracker state written, so the next one is written whatever its values. */
    public void forgetTrackerState()
    {
        lastTrackerState = null;
    }

    // =========================================================================
    // Deletion methods
    // =========================================================================

    /**
     * Deletes all documents belonging to a transaction.
     * Query: {@code INTXID:<transactionId>}
     */
    public void deleteByTransactionId(Long transactionId) throws IOException
    {
        deleteByQuery(SolrDocumentMapper.FIELD_INTXID + ":" + transactionId);
    }

    /**
     * Deletes all documents belonging to an ACL change set.
     * Query: {@code INACLTXID:<aclChangeSetId>}
     */
    public void deleteByAclChangeSetId(Long aclChangeSetId) throws IOException
    {
        deleteByQuery(SolrDocumentMapper.FIELD_INACLTXID + ":" + aclChangeSetId);
    }

    /**
     * Deletes the ACL document of a given ACL, leaving the nodes that reference it.
     * Query: {@code ACLID:<aclId> AND DOC_TYPE:Acl}
     */
    public void deleteByAclId(Long aclId) throws IOException
    {
        deleteByQuery(SolrDocumentMapper.FIELD_ACLID + ":" + aclId + " AND " + SolrDocumentMapper.FIELD_DOC_TYPE + ":"
                + SolrDocumentMapper.DOC_TYPE_ACL);
    }

    /**
     * Deletes all documents for a given node.
     * Query: {@code DBID:<nodeId>}
     */
    public void deleteByNodeId(Long nodeId) throws IOException
    {
        deleteByQuery(SolrDocumentMapper.FIELD_DBID + ":" + nodeId);
    }

    /**
     * Deletes all node documents with DBID greater than the given value.
     * Query: {@code DBID:{<dbid> TO *}}
     */
    public void maintainCap(long dbid) throws IOException
    {
        deleteByQuery(SolrDocumentMapper.FIELD_DBID + ":{" + dbid + " TO *}");
    }

    // =========================================================================
    // Indexing methods
    // =========================================================================

    /**
     * Indexes a transaction document. If {@code overwrite} is true, the document
     * will replace any existing document with the same ID (Solr's default behavior
     * when sending a document with the same unique key).
     */
    public void indexTransaction(Transaction info, boolean overwrite) throws IOException
    {
        SolrInputDocument doc = documentMapper.toTransactionDoc(info);
        addDocument(doc);
    }

    /**
     * Re-indexes a transaction with the cascade flag set to 0 (processed).
     * Called by the CascadeTracker after cascade updates have been applied.
     */
    public void updateTransactionCascadeProcessed(Transaction info) throws IOException
    {
        SolrInputDocument doc = documentMapper.toTransactionDoc(info);
        doc.setField(SolrDocumentMapper.FIELD_CASCADE_FLAG, 0);
        addDocument(doc);
    }

    /**
     * Indexes an ACL change set document.
     */
    public void indexAclTransaction(AclChangeSet changeSet, boolean overwrite) throws IOException
    {
        SolrInputDocument doc = documentMapper.toAclChangeSetDoc(changeSet);
        addDocument(doc);
    }

    /**
     * Indexes ACL documents. Returns the elapsed time in nanoseconds.
     *
     * @param aclReaderList the list of ACL readers to index
     * @param overwrite     whether to overwrite existing documents
     * @return elapsed time in nanoseconds
     */
    public long indexAcl(List<AclReaders> aclReaderList, boolean overwrite) throws IOException
    {
        long start = System.nanoTime();
        List<SolrInputDocument> docs = documentMapper.toAclDocs(aclReaderList);
        if (!docs.isEmpty())
        {
            addDocuments(docs);
        }
        return System.nanoTime() - start;
    }

    /**
     * Indexes a single node. This simplified implementation creates a structural
     * document using {@link SolrDocumentMapper#toNodeDoc(Node, NodeMetaData)}.
     *
     * <p>In the full implementation, this would handle node status (DELETED, UPDATED,
     * UNKNOWN, NON_SHARD_*), fetch metadata from the repository, handle content
     * extraction, etc. For now, only UPDATED/UNKNOWN status nodes with externally
     * provided metadata are supported as a skeleton.</p>
     *
     * <p>For deleted nodes, the node document is removed by DBID.</p>
     */
    public void indexNode(Node node, boolean overwrite) throws IOException
    {
        Node.SolrApiNodeStatus status = node.getStatus();

        if (status == Node.SolrApiNodeStatus.DELETED
                || status == Node.SolrApiNodeStatus.NON_SHARD_DELETED)
        {
            deleteByNodeId(node.getId());
            return;
        }

        if (repositoryClient == null)
        {
            LOGGER.warn("indexNode: repositoryClient is null — cannot fetch metadata for node {}. "
                    + "Pass a SOLRAPIClient to the SolrJIndexingService constructor.", node.getId());
            return;
        }

        NodeMetaDataParameters nmdp = metaDataParameters(Collections.singletonList(node.getId()));

        try
        {
            List<NodeMetaData> metadatas = repositoryClient.getNodesMetaData(nmdp);
            if (metadatas == null || metadatas.isEmpty())
            {
                LOGGER.warn("No metadata returned for node {}", node.getId());
                return;
            }
            indexNode(node, metadatas.get(0), overwrite);
        }
        catch (IOException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new IOException("Failed to fetch metadata for node " + node.getId(), e);
        }
    }

    /**
     * Indexes a single node with the given metadata. This is the method that
     * should be called when metadata is already available (e.g., from the tracker).
     */
    public void indexNode(Node node, NodeMetaData metadata, boolean overwrite) throws IOException
    {
        long start = System.nanoTime();
        SolrInputDocument doc = buildNodeDoc(node, metadata);
        if (doc == null)
        {
            return;
        }
        deleteErrorDocs(Collections.singletonList(node.getId()));
        addDocument(doc);
        recordNodeTimes(System.nanoTime() - start, 1);
    }

    /**
     * Builds the Solr document for a node, or returns {@code null} when the node must not
     * be indexed. A deleted node is removed from the index as a side effect.
     */
    private SolrInputDocument buildNodeDoc(Node node, NodeMetaData metadata) throws IOException
    {
        Node.SolrApiNodeStatus status = node.getStatus();

        if (status == Node.SolrApiNodeStatus.DELETED
                || status == Node.SolrApiNodeStatus.NON_SHARD_DELETED)
        {
            deleteByNodeId(node.getId());
            return null;
        }

        // Check index control — mirrors upstream SolrInformationServer (line 1764-1777).
        // Nodes with cm:isIndexed=false (e.g. Share dashboard config) are not indexed.
        if (!isNodeIndexable(metadata))
        {
            LOGGER.debug("Node {} has cm:isIndexed=false — skipping indexing", node.getId());
            return recordUnindexedNodes ? documentMapper.toUnindexedNodeDoc(metadata) : null;
        }

        return documentMapper.toNodeDoc(node, metadata);
    }

    /**
     * Records that indexing the node threw, so the failure surfaces in {@code REPORT} and in
     * the index status API instead of living in the logs alone.
     */
    private void recordIndexingError(long dbId, Long txnId, Exception cause) throws IOException
    {
        try
        {
            addDocument(documentMapper.toErrorNodeDoc(dbId, txnId, cause));
        }
        catch (Exception e)
        {
            if (isSolrUnavailable(e))
            {
                throw new IOException("Could not record the indexing error of node " + dbId
                        + ", Solr is unavailable", e);
            }
            LOGGER.warn("Could not record the indexing error of node {}: {}", dbId, e.getMessage(), e);
        }
    }

    /**
     * Drops the error documents of the given nodes in a single update, so a node that indexes
     * correctly again stops being reported as failed. A node with no error document is not
     * charged a query first: the delete is issued for the whole batch either way.
     */
    private void deleteErrorDocs(Collection<Long> dbIds)
    {
        if (dbIds.isEmpty())
        {
            return;
        }
        List<String> ids = new ArrayList<>(dbIds.size());
        for (Long dbId : dbIds)
        {
            ids.add(SolrDocumentMapper.getErrorDocumentId(dbId));
        }
        try
        {
            indexModified.set(true);
            solrClient.deleteById(collection, ids);
        }
        catch (Exception e)
        {
            LOGGER.warn("Could not delete the error documents of {} nodes: {}", ids.size(), e.getMessage(), e);
        }
    }

    /**
     * Spreads the time taken to build and write {@code docCount} node documents over
     * that many samples, so {@code MeanNodeIndexTimeMs} stays a per-node figure whether
     * the documents were written one by one or as a batch.
     */
    private void recordNodeTimes(long elapsed, int docCount)
    {
        if (trackerStats == null || docCount < 1)
        {
            return;
        }
        long perNode = elapsed / docCount;
        for (int i = 0; i < docCount; i++)
        {
            trackerStats.addNodeTime(perNode);
        }
    }

    /**
     * Builds the metadata request for the given nodes.
     *
     * <p>Child ids and child associations are excluded: {@link SolrDocumentMapper#toNodeDoc}
     * reads neither, and a folder with many children would otherwise carry every child
     * reference in its metadata response.</p>
     */
    private static NodeMetaDataParameters metaDataParameters(List<Long> nodeIds)
    {
        NodeMetaDataParameters nmdp = new NodeMetaDataParameters();
        nmdp.setNodeIds(nodeIds);
        nmdp.setMaxResults(nodeIds.size());
        nmdp.setIncludeChildIds(false);
        nmdp.setIncludeChildAssociations(false);
        return nmdp;
    }

    /**
     * Checks whether a node should be indexed based on the {@code cm:isIndexed} property.
     * Mirrors upstream {@code SolrInformationServer} index control check.
     *
     * @return true if the node should be indexed (default when property is absent)
     */
    private static boolean isNodeIndexable(NodeMetaData metadata)
    {
        Map<QName, PropertyValue> properties = metadata.getProperties();
        if (properties == null)
        {
            return true;
        }
        PropertyValue pValue = properties.get(ContentModel.PROP_IS_INDEXED);
        if (pValue instanceof StringPropertyValue stringProp)
        {
            return Boolean.parseBoolean(stringProp.getValue());
        }
        return true;
    }

    /**
     * Indexes a batch of nodes, fetching the metadata of the whole batch from the
     * repository in a single call. Falls back to one call per node when the batch
     * call fails, so a single unreadable node cannot drop the whole batch.
     */
    public void indexNodes(List<Node> nodes, boolean overwrite) throws IOException
    {
        if (nodes == null || nodes.isEmpty())
        {
            return;
        }

        Map<Long, Node> pending = new LinkedHashMap<>();
        for (Node node : nodes)
        {
            Node.SolrApiNodeStatus status = node.getStatus();
            if (status == Node.SolrApiNodeStatus.DELETED
                    || status == Node.SolrApiNodeStatus.NON_SHARD_DELETED)
            {
                try
                {
                    deleteByNodeId(node.getId());
                }
                catch (Exception e)
                {
                    LOGGER.warn("Failed to delete node {} — skipping: {}", node.getId(), e.getMessage(), e);
                }
            }
            else
            {
                pending.put(node.getId(), node);
            }
        }

        if (pending.isEmpty())
        {
            return;
        }

        if (repositoryClient == null)
        {
            LOGGER.warn("indexNodes: repositoryClient is null — cannot fetch metadata for {} nodes.",
                    pending.size());
            return;
        }

        List<NodeMetaData> metadatas;
        try
        {
            metadatas = repositoryClient.getNodesMetaData(
                    metaDataParameters(new ArrayList<>(pending.keySet())));
        }
        catch (Exception e)
        {
            LOGGER.warn("Batch metadata fetch failed for {} nodes, falling back to one node at a time: {}",
                    pending.size(), e.getMessage(), e);
            indexNodesIndividually(pending.values(), overwrite);
            return;
        }

        if (metadatas == null)
        {
            LOGGER.warn("No metadata returned for a batch of {} nodes", pending.size());
            return;
        }

        long start = System.nanoTime();
        List<SolrInputDocument> docs = new ArrayList<>();
        List<Long> written = new ArrayList<>();
        for (NodeMetaData metadata : metadatas)
        {
            Node node = pending.remove(metadata.getId());
            if (node == null)
            {
                continue;
            }
            try
            {
                SolrInputDocument doc = buildNodeDoc(node, metadata);
                if (doc != null)
                {
                    docs.add(doc);
                    written.add(node.getId());
                }
            }
            catch (Exception e)
            {
                LOGGER.warn("Failed to index node {} — recorded as an error node: {}",
                        node.getId(), e.getMessage(), e);
                recordIndexingError(node.getId(), node.getTxnId(), e);
            }
        }

        if (!docs.isEmpty())
        {
            deleteErrorDocs(written);
            writeNodeDocs(docs);
            recordNodeTimes(System.nanoTime() - start, docs.size());
        }

        for (Long nodeId : pending.keySet())
        {
            LOGGER.warn("No metadata returned for node {}", nodeId);
        }
    }

    /**
     * Writes the batch in a single Solr update, falling back to one update per document
     * when that fails, so one rejected document cannot drop its neighbours.
     */
    private void writeNodeDocs(List<SolrInputDocument> docs) throws IOException
    {
        try
        {
            addDocuments(docs);
            return;
        }
        catch (Exception e)
        {
            if (isSolrUnavailable(e))
            {
                throw new IOException(
                        "Batch write of " + docs.size() + " node documents failed, Solr is unavailable", e);
            }
            LOGGER.warn("Solr rejected a batch of {} node documents, isolating the offending ones: {}",
                    docs.size(), e.getMessage(), e);
        }

        for (SolrInputDocument doc : docs)
        {
            try
            {
                addDocument(doc);
            }
            catch (Exception e)
            {
                if (isSolrUnavailable(e))
                {
                    throw new IOException("Writing node document " + dbidOf(doc)
                            + " failed, Solr is unavailable", e);
                }
                LOGGER.warn("Solr rejected node document {} — recorded as an error node: {}",
                        dbidOf(doc), e.getMessage(), e);
                recordIndexingError(dbidOf(doc), longFieldOf(doc, SolrDocumentMapper.FIELD_INTXID), e);
            }
        }
    }

    /**
     * Tells an unreachable or failing Solr from a document Solr refuses. The first must reach
     * the caller: {@code NodeIndexWorker.onFail} then sets the tracker's rollback flag, which
     * is what keeps the transaction cursor from moving past nodes that were never written. The
     * second, and any failure to build a document, is final — retrying changes nothing, so the
     * node is recorded as an error node instead of stalling the core.
     */
    private static boolean isSolrUnavailable(Throwable failure)
    {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
        {
            if (cause instanceof SolrException solrException)
            {
                return solrException.code() != SOLR_REJECTED_DOCUMENT;
            }
            if (cause instanceof SolrServerException
                    || cause instanceof ConnectException
                    || cause instanceof SocketTimeoutException)
            {
                return true;
            }
        }
        return false;
    }

    private static long dbidOf(SolrInputDocument doc)
    {
        Long dbid = longFieldOf(doc, SolrDocumentMapper.FIELD_DBID);
        return dbid != null ? dbid : -1L;
    }

    private static Long longFieldOf(SolrInputDocument doc, String field)
    {
        Object value = doc.getFieldValue(field);
        return value instanceof Number number ? number.longValue() : null;
    }

    private void indexNodesIndividually(Collection<Node> nodes, boolean overwrite) throws IOException
    {
        for (Node node : nodes)
        {
            try
            {
                indexNode(node, overwrite);
            }
            catch (Exception e)
            {
                if (isSolrUnavailable(e))
                {
                    throw new IOException("Indexing node " + node.getId()
                            + " failed, Solr is unavailable", e);
                }
                LOGGER.warn("Failed to index node {} — recorded as an error node: {}",
                        node.getId(), e.getMessage(), e);
                recordIndexingError(node.getId(), node.getTxnId(), e);
            }
        }
    }

    /**
     * Processes cascade updates for parent nodes whose path/structure changed.
     * For each parent, finds all descendants via ANCESTOR query, fetches fresh
     * metadata from the repository, and re-indexes them.
     */
    public void cascadeNodes(List<NodeMetaData> nodeMetaDatas, boolean overwrite) throws IOException
    {
        if (queryService == null || repositoryClient == null)
        {
            LOGGER.debug("cascadeNodes called for {} nodes but queryService or repositoryClient is null — skipping.",
                    nodeMetaDatas.size());
            return;
        }

        for (NodeMetaData parentMeta : nodeMetaDatas)
        {
            if (!mayHaveChildren(parentMeta))
            {
                LOGGER.debug("cascadeNodes: skipping node {} — type/aspects have no child associations",
                        parentMeta.getId());
                continue;
            }

            if (parentMeta.getNodeRef() == null)
            {
                LOGGER.warn("cascadeNodes: skipping node {} — nodeRef is null", parentMeta.getId());
                continue;
            }

            String parentNodeRef = parentMeta.getNodeRef().toString();
            long parentTxnId = parentMeta.getTxnId();

            Map<Long, Long> descendants = queryService.getDescendantNodeIds(parentNodeRef);
            LOGGER.debug("cascadeNodes: node {} has {} descendants to check", parentMeta.getId(), descendants.size());

            // Filter descendants: only cascade those with txnId < parent txnId
            List<Long> childDbIds = new ArrayList<>();
            for (Map.Entry<Long, Long> entry : descendants.entrySet())
            {
                if (entry.getValue() < parentTxnId)
                {
                    childDbIds.add(entry.getKey());
                }
            }

            if (childDbIds.isEmpty())
            {
                LOGGER.debug("cascadeNodes: no descendants to update for node {}", parentMeta.getId());
                continue;
            }

            LOGGER.debug("cascadeNodes: re-indexing {} descendants for parent node {}", childDbIds.size(), parentMeta.getId());
            reindexDescendants(childDbIds, overwrite);
        }
    }

    /**
     * Checks whether the given node's type or aspects declare child associations,
     * meaning the node could potentially have children in the repository.
     */
    boolean mayHaveChildren(NodeMetaData metadata)
    {
        if (dictionaryService == null)
        {
            return true;
        }

        DictionaryComponent dictionary = dictionaryService.getDictionaryComponent();

        QName typeName = metadata.getType();
        if (typeName != null)
        {
            try
            {
                TypeDefinition typeDef = dictionary.getType(typeName);
                if (typeDef != null && typeDef.getChildAssociations() != null
                        && !typeDef.getChildAssociations().isEmpty())
                {
                    return true;
                }
            }
            catch (Exception e)
            {
                LOGGER.trace("Could not resolve type {} in dictionary", typeName, e);
            }
        }

        Set<QName> aspects = metadata.getAspects();
        if (aspects != null)
        {
            for (QName aspectName : aspects)
            {
                try
                {
                    AspectDefinition aspectDef = dictionary.getAspect(aspectName);
                    if (aspectDef != null && aspectDef.getChildAssociations() != null
                            && !aspectDef.getChildAssociations().isEmpty())
                    {
                        return true;
                    }
                }
                catch (Exception e)
                {
                    LOGGER.trace("Could not resolve aspect {} in dictionary", aspectName, e);
                }
            }
        }

        return false;
    }

    /**
     * Fetches fresh metadata from the repository for the given descendant node IDs
     * and re-indexes each one as a full document.
     */
    private void reindexDescendants(List<Long> childDbIds, boolean overwrite) throws IOException
    {
        int batchSize = 50;
        for (int i = 0; i < childDbIds.size(); i += batchSize)
        {
            List<Long> batch = childDbIds.subList(i, Math.min(i + batchSize, childDbIds.size()));

            NodeMetaDataParameters nmdp = metaDataParameters(batch);

            List<NodeMetaData> metadatas;
            try
            {
                metadatas = repositoryClient.getNodesMetaData(nmdp);
            }
            catch (Exception e)
            {
                LOGGER.warn("cascadeNodes: failed to fetch metadata for batch starting at index {} — skipping: {}",
                        i, e.getMessage());
                continue;
            }

            if (metadatas == null)
            {
                continue;
            }

            for (NodeMetaData childMeta : metadatas)
            {
                try
                {
                    // The Node parameter is unused by toNodeDoc — passing null is safe.
                    SolrInputDocument doc = documentMapper.toNodeDoc(null, childMeta);
                    addDocument(doc);
                }
                catch (Exception e)
                {
                    LOGGER.warn("cascadeNodes: failed to re-index descendant {} — skipping: {}",
                            childMeta.getId(), e.getMessage());
                }
            }
        }
    }

    /**
     * Updates text content for a document by fetching transformed text from the
     * Alfresco Repository and re-indexing the full document with content fields.
     *
     * <p>The flow is:
     * <ol>
     *   <li>Fetch node metadata from the repository</li>
     *   <li>Rebuild the full SolrInputDocument (metadata + structural fields)</li>
     *   <li>For each ContentPropertyValue, fetch text content from the repository</li>
     *   <li>Add content fields (text, transform status/exception/duration)</li>
     *   <li>Mark as synchronized and send to Solr</li>
     * </ol>
     *
     * @return false when the text of a content property failed to transform
     */
    public boolean updateContent(TenantDbId docRef) throws IOException
    {
        if (repositoryClient == null)
        {
            LOGGER.warn("updateContent: repositoryClient is null — cannot fetch content for DBID={}", docRef.dbId);
            return true;
        }

        // 1. Fetch node metadata
        NodeMetaDataParameters nmdp = new NodeMetaDataParameters();
        nmdp.setNodeIds(Collections.singletonList(docRef.dbId));
        nmdp.setMaxResults(1);

        List<NodeMetaData> metadatas;
        try
        {
            metadatas = repositoryClient.getNodesMetaData(nmdp);
        }
        catch (Exception e)
        {
            throw new IOException("Failed to fetch metadata for DBID=" + docRef.dbId, e);
        }

        if (metadatas == null || metadatas.isEmpty())
        {
            // Node may have been deleted or is inaccessible from the repository.
            // Mark as irrecoverable (-30) so the ContentTracker stops retrying this DBID.
            LOGGER.warn("No metadata returned for DBID={} — marking as irrecoverable", docRef.dbId);
            markContentIrrecoverable(docRef.tenant, docRef.dbId);
            return true;
        }

        NodeMetaData metadata = metadatas.get(0);

        // 2. Rebuild the full document (we need all fields since partial update is not possible)
        Node node = new Node();
        node.setId(metadata.getId());
        node.setTxnId(metadata.getTxnId());
        node.setStatus(Node.SolrApiNodeStatus.UPDATED);

        SolrInputDocument doc = documentMapper.toNodeDoc(node, metadata);

        // 3. Fetch and add content for each content property
        Map<QName, PropertyValue> properties = metadata.getProperties();
        boolean contentExtracted = false;
        boolean transformFailed = false;
        if (properties != null)
        {
            for (Map.Entry<QName, PropertyValue> entry : properties.entrySet())
            {
                if (entry.getValue() instanceof ContentPropertyValue contentProp)
                {
                    QName propQName = entry.getKey();
                    boolean ok = fetchAndAddContent(doc, docRef.dbId, propQName, contentProp.getLocale());
                    if (ok)
                    {
                        contentExtracted = true;
                    }
                    if (SolrApiContentStatus.TRANSFORM_FAILED.name().equals(
                            doc.getFieldValue("content@s__tr_status@" + propQName)))
                    {
                        transformFailed = true;
                    }
                }
            }
        }

        // 4. Mark as synchronized
        doc.setField(SolrDocumentMapper.FIELD_LAST_INCOMING_CONTENT_VERSION_ID,
                SolrDocumentMapper.CONTENT_UPDATED_MARKER);
        doc.setField(SolrDocumentMapper.FIELD_FTSSTATUS, "Clean");

        // 5. Send to Solr
        addDocument(doc);

        if (contentExtracted)
        {
            LOGGER.debug("Content extracted and indexed for DBID={}", docRef.dbId);
        }
        else
        {
            LOGGER.debug("No extractable content for DBID={}, marked as Clean", docRef.dbId);
        }
        return !transformFailed;
    }

    /**
     * Fetches text content for a single content property from the repository
     * and adds the corresponding Solr fields to the document.
     *
     * @return true if text content was successfully extracted
     */
    private boolean fetchAndAddContent(SolrInputDocument doc, long dbId, QName propQName, java.util.Locale locale) throws IOException
    {
        String qnameSuffix = propQName.toString();

        try (GetTextContentResponse response = repositoryClient.getTextContent(dbId, propQName, null))
        {
            SolrApiContentStatus status = response.getStatus();

            // Transform status fields
            doc.setField("content@s__tr_status@" + qnameSuffix, status.name());
            if (response.getTransformException() != null)
            {
                doc.setField("content@s__tr_ex@" + qnameSuffix, response.getTransformException());
            }
            if (response.getTransformDuration() != null)
            {
                doc.setField("content@s__tr_time@" + qnameSuffix, response.getTransformDuration());
            }

            if (status != SolrApiContentStatus.OK)
            {
                LOGGER.debug("Content status for DBID={} prop={}: {}", dbId, propQName, status);
                return false;
            }

            // Read the content stream
            InputStream contentStream = response.getContent();
            if (contentStream == null)
            {
                return false;
            }

            // Handle gzip decompression
            String encoding = response.getContentEncoding();
            if ("gzip".equalsIgnoreCase(encoding))
            {
                contentStream = new GZIPInputStream(contentStream);
            }

            String textContent = readContentStream(contentStream);
            if (textContent != null && !textContent.isEmpty())
            {
                // Format: \u0000language\u0000text for alfrescoFieldType / MLAnalayser.
                // The language (not the full locale) is used as prefix so the AFTS query
                // parser can match with {en}term, {fr}term etc.
                // Mirrors upstream SolrInformationServer.languageFrom(locale).
                //
                // Write to the stored field (content@s_stored_t_c__@). The copyField
                // directives in generated_copy_fields.xml populate content@s__lt@ etc.
                // This also enables highlighting via AlfrescoSolrHighlighter.
                String language = contentLanguage(textContent, locale);
                doc.addField("content@s_stored_t_c__@" + qnameSuffix, "\u0000" + language + "\u0000" + textContent);
                return true;
            }
        }
        catch (IOException e)
        {
            throw new IOException("Failed to fetch content for DBID=" + dbId + " prop=" + propQName, e);
        }
        catch (Exception e)
        {
            LOGGER.warn("Failed to fetch content for DBID={} prop={}: {}", dbId, propQName, e.getMessage());
            doc.setField("content@s__tr_status@" + qnameSuffix, "TRANSFORM_FAILED");
            doc.setField("content@s__tr_ex@" + qnameSuffix, e.getMessage());
        }

        return false;
    }

    /**
     * Returns the analysis language of extracted content: the detected one when the detector
     * is set and answers, otherwise the language of the locale declared on the content.
     */
    private String contentLanguage(String textContent, java.util.Locale declaredLocale)
    {
        String declared = languageFromLocale(declaredLocale);
        if (contentLanguageDetector == null)
        {
            return declared;
        }
        return contentLanguageDetector.detect(textContent).orElse(declared);
    }

    /**
     * Extracts the language part from a Locale (e.g. "en" from Locale("en", "")).
     * Mirrors upstream {@code SolrInformationServer.languageFrom(String)}.
     */
    private static String languageFromLocale(java.util.Locale locale)
    {
        if (locale == null)
        {
            return "";
        }
        String localeStr = locale.toString();
        int sep = localeStr.indexOf('_');
        return sep == -1 ? localeStr : localeStr.substring(0, sep);
    }

    /**
     * Reads a content stream into a String, respecting the content stream limit.
     */
    private String readContentStream(InputStream stream) throws IOException
    {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8)))
        {
            char[] buffer = new char[8192];
            long totalRead = 0;
            int charsRead;
            while ((charsRead = reader.read(buffer)) != -1)
            {
                totalRead += charsRead;
                if (totalRead > contentStreamLimit)
                {
                    sb.append(buffer, 0, (int) (charsRead - (totalRead - contentStreamLimit)));
                    LOGGER.debug("Content stream limit reached ({} bytes)", contentStreamLimit);
                    break;
                }
                sb.append(buffer, 0, charsRead);
            }
        }
        return sb.toString();
    }

    /**
     * Creates a special "cap" state document that records the index cap DBID.
     * The DBID is stored as a negative value to distinguish it from real node DBIDs.
     */
    public void capIndex(long dbid) throws IOException
    {
        SolrInputDocument doc = new SolrInputDocument();
        doc.addField(SolrDocumentMapper.FIELD_SOLR4_ID, INDEX_CAP_ID);
        doc.addField(SolrDocumentMapper.FIELD_VERSION, 0);
        doc.addField(SolrDocumentMapper.FIELD_DBID, -dbid);
        doc.addField(SolrDocumentMapper.FIELD_DOC_TYPE, DOC_TYPE_STATE);
        addDocument(doc);
    }

    /**
     * Re-indexes nodes matching the given query. In the embedded implementation,
     * this queries the local index, extracts DBIDs, and re-indexes those nodes.
     *
     * <p>In the remote implementation, this is not yet supported because it requires
     * querying the remote Solr for matching document DBIDs, then fetching metadata
     * from the repository, and re-indexing. This will be implemented when
     * {@code SolrJQueryService} provides the necessary query support.</p>
     */
    public void reindexNodeByQuery(String query) throws IOException
    {
        LOGGER.warn("reindexNodeByQuery is not yet implemented in remote mode. Query: {}", query);
        throw new UnsupportedOperationException(
                "reindexNodeByQuery is not yet implemented in remote mode");
    }

    // =========================================================================
    // Tracker state
    // =========================================================================

    /**
     * Writes the tracker state document so that the ConsistencyComponent
     * can read {@code lastTxIdOnServer} from the index and compute {@code txRemaining}.
     */
    public void updateTrackerState(long lastTxIdOnServer, long lastTxCommitTimeOnServer) throws IOException
    {
        TrackerStateValues values = new TrackerStateValues(lastTxIdOnServer, lastTxCommitTimeOnServer);
        if (values.equals(lastTrackerState))
        {
            return;
        }
        SolrInputDocument doc = documentMapper.toTrackerStateDoc(lastTxIdOnServer, lastTxCommitTimeOnServer);
        addDocument(doc);
        lastTrackerState = values;
    }

    /**
     * Marks a document as irrecoverable for content extraction (-30).
     * This is used when the repository returns no metadata for a DBID,
     * typically because the node has been deleted or is otherwise inaccessible.
     * The irrecoverable marker ensures the ContentTracker stops retrying this
     * document, while remaining distinguishable from genuinely up-to-date
     * content (-20/Clean).
     */
    private void markContentIrrecoverable(String tenant, long dbId) throws IOException
    {
        SolrInputDocument doc = new SolrInputDocument();
        doc.setField(SolrDocumentMapper.FIELD_SOLR4_ID,
                SolrDocumentMapper.getNodeDocumentId(tenant != null ? tenant : "", dbId));
        doc.setField(SolrDocumentMapper.FIELD_LAST_INCOMING_CONTENT_VERSION_ID,
                Collections.singletonMap("set", SolrDocumentMapper.CONTENT_IRRECOVERABLE_MARKER));
        doc.setField(SolrDocumentMapper.FIELD_FTSSTATUS,
                Collections.singletonMap("set", "Clean"));
        addDocument(doc);
    }

    // =========================================================================
    // Indexing error markers
    // =========================================================================

    /**
     * Marks a node with HAS_INDEXING_ERROR:true via atomic update.
     */
    public void markIndexingError(long dbId, String tenant) throws IOException
    {
        SolrInputDocument doc = new SolrInputDocument();
        doc.setField(SolrDocumentMapper.FIELD_SOLR4_ID,
                SolrDocumentMapper.getNodeDocumentId(tenant != null ? tenant : "", dbId));
        doc.setField("HAS_INDEXING_ERROR",
                Collections.singletonMap("set", "true"));
        addDocument(doc);
    }

    /**
     * Clears HAS_INDEXING_ERROR on a node via atomic update.
     */
    public void clearIndexingError(long dbId, String tenant) throws IOException
    {
        SolrInputDocument doc = new SolrInputDocument();
        doc.setField(SolrDocumentMapper.FIELD_SOLR4_ID,
                SolrDocumentMapper.getNodeDocumentId(tenant != null ? tenant : "", dbId));
        doc.setField("HAS_INDEXING_ERROR",
                Collections.singletonMap("set", "false"));
        addDocument(doc);
    }

    // =========================================================================
    // Internal helpers
    // =========================================================================

    private void addDocument(SolrInputDocument doc) throws IOException
    {
        try
        {
            indexModified.set(true);
            solrClient.add(collection, doc);
        }
        catch (SolrServerException e)
        {
            throw new IOException("Failed to add document to Solr collection '" + collection + "'", e);
        }
    }

    private void addDocuments(List<SolrInputDocument> docs) throws IOException
    {
        try
        {
            indexModified.set(true);
            solrClient.add(collection, docs);
        }
        catch (SolrServerException e)
        {
            throw new IOException("Failed to add documents to Solr collection '" + collection + "'", e);
        }
    }

    private void deleteByQuery(String query) throws IOException
    {
        try
        {
            indexModified.set(true);
            solrClient.deleteByQuery(collection, query);
        }
        catch (SolrServerException e)
        {
            throw new IOException("Failed to delete by query '" + query + "' from Solr collection '" + collection + "'", e);
        }
    }

    private record TrackerStateValues(long lastTxIdOnServer, long lastTxCommitTimeOnServer)
    {
    }
}
