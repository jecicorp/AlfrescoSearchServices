/*
 * #%L
 * Alfresco Search Services
 * %%
 * Copyright (C) 2005 - 2020 Alfresco Software Limited
 * %%
 * This file is part of the Alfresco software.
 * If the software was purchased under a paid Alfresco license, the terms of
 * the paid license agreement will prevail.  Otherwise, the software is
 * provided under the following open source license terms:
 *
 * Alfresco is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Alfresco is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Alfresco. If not, see <http://www.gnu.org/licenses/>.
 * #L%
 */

package org.alfresco.indexing.tracker;

import static java.util.Optional.empty;
import static java.util.Optional.ofNullable;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

import org.alfresco.indexing.server.InformationServer;
import org.alfresco.solr.TrackerState;
import org.alfresco.solr.client.SOLRAPIClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * @author Joel Bernstein
 **/

public class CommitTracker extends AbstractTracker
{
    private long lastCommit;
    private long lastSearcherOpened;
    private long commitInterval;
    private long newSearcherInterval;
    private MetadataTracker metadataTracker;
    private AclTracker aclTracker;
    private ContentTracker contentTracker;
    /** The cascade tracker. Note that this may be empty if cascade tracking is disabled. */
    private Optional<CascadeTracker> cascadeTracker = empty();
    private AtomicInteger rollbackCount = new AtomicInteger(0);
    private final List<CommitListener> commitListeners = new CopyOnWriteArrayList<>();
    private LongSupplier clock = System::currentTimeMillis;

    protected final static Logger LOGGER = LoggerFactory.getLogger(CommitTracker.class);

    // Share run and write locks across all CommitTracker threads
    private static Map<String, Semaphore> RUN_LOCK_BY_CORE = new ConcurrentHashMap<>();
    private static Map<String, Semaphore> WRITE_LOCK_BY_CORE = new ConcurrentHashMap<>();
    @Override
    public Semaphore getWriteLock()
    {
        return WRITE_LOCK_BY_CORE.get(coreName);
    }
    @Override
    public Semaphore getRunLock()
    {
        return RUN_LOCK_BY_CORE.get(coreName);
    }

    /**
     * Default constructor, for testing.
     **/
    CommitTracker()
    {
        super(Tracker.Type.COMMIT);
    }

    public CommitTracker(Properties p,
                         SOLRAPIClient client,
                         String coreName,
                         InformationServer informationServer,
                         List<Tracker> trackers)
    {
        super(p, client, coreName, informationServer, Tracker.Type.COMMIT);

        //Set the trackers
        for(Tracker tracker : trackers) {
            if(tracker instanceof MetadataTracker) {
                this.metadataTracker = (MetadataTracker) tracker;
            } else if(tracker instanceof AclTracker) {
                this.aclTracker = (AclTracker)tracker;
            } else if(tracker instanceof ContentTracker) {
                this.contentTracker = (ContentTracker)tracker;
            } else if(tracker instanceof CascadeTracker) {
                this.cascadeTracker = ofNullable((CascadeTracker) tracker);
            }
        }

        commitInterval = Long.parseLong(p.getProperty("alfresco.commitInterval", "60000")); // Default: commit once per minute
        newSearcherInterval = Integer.parseInt(p.getProperty("alfresco.newSearcherInterval", "120000")); // Default: Open searchers every two minutes
        lastSearcherOpened = lastCommit = System.currentTimeMillis();

        RUN_LOCK_BY_CORE.put(coreName, new Semaphore(1, true));
        WRITE_LOCK_BY_CORE.put(coreName, new Semaphore(1, true));
    }

    public boolean hasMaintenance()
    {
        return (metadataTracker.hasMaintenance() || aclTracker.hasMaintenance());
    }

    public int getRollbackCount()
    {
        return rollbackCount.get();
    }

    /**
     * @param listener called after each commit of this core, on the commit thread, once the write locks are released
     */
    public void addCommitListener(CommitListener listener)
    {
        commitListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /** @return the listeners called after each commit of this core */
    public List<CommitListener> getCommitListeners()
    {
        return List.copyOf(commitListeners);
    }

    /** Replaces the source of the current time, in milliseconds. */
    void setClock(LongSupplier clock)
    {
        this.clock = clock;
    }

    public void maintenance() throws Exception
    {
        metadataTracker.maintenance();
        aclTracker.maintenance();
    }

    @Override
    protected void doTrack(String iterationId) throws Throwable
    {
        long currentTime = clock.getAsLong();
        boolean hasMaintenance = hasMaintenance();
        boolean commitDue = (currentTime - lastCommit) > commitInterval;
        boolean openSearcherNeeded = (currentTime - lastSearcherOpened) > newSearcherInterval;
        boolean rollbackRequested = metadataTracker.getRollback() || aclTracker.getRollback();

        boolean commitNeeded = hasMaintenance
                || (commitDue && (rollbackRequested || infoSrv.isIndexModified()))
                || (openSearcherNeeded && infoSrv.isSearcherPending());
        if(!commitNeeded)
        {
            return;
        }

        boolean committed = false;
        try
        {
            metadataTracker.getWriteLock().acquire();
            assert(metadataTracker.getWriteLock().availablePermits() == 0);

            aclTracker.getWriteLock().acquire();
            assert(aclTracker.getWriteLock().availablePermits() == 0);

            if(metadataTracker.getRollback() || aclTracker.getRollback())
            {
                doRollback();
                return;
            }

            // The disable-indexing command should happen while the commit tracker is here.
            if (hasMaintenance)
            {
                maintenance();
            }

            if (metadataTracker.isEnabled() && aclTracker.isEnabled())
            {
                // Write tracker state so ConsistencyComponent can compute txRemaining
                TrackerState txState = metadataTracker.getTrackerState();
                infoSrv.updateTrackerState(
                        txState.getLastTxIdOnServer(),
                        txState.getLastTxCommitTimeOnServer());

                boolean searcherOpened = commitBetweenCascades(openSearcherNeeded);
                lastCommit = currentTime;
                committed = true;
                if(searcherOpened)
                {
                    lastSearcherOpened = currentTime;
                }
                LOGGER.info("{}-[CORE {}] Commit done (searcherOpened={})", iterationId, coreName, searcherOpened);
            }
            else
            {
                doRollback();
            }
        }
        finally
        {
            metadataTracker.getWriteLock().release();
            aclTracker.getWriteLock().release();
        }

        if (committed)
        {
            notifyCommitListeners();
        }
    }

    private boolean commitBetweenCascades(boolean openSearcher) throws IOException, InterruptedException
    {
        if (cascadeTracker.isEmpty())
        {
            return infoSrv.commit(openSearcher);
        }
        Semaphore cascadeLock = cascadeTracker.get().getWriteLock();
        cascadeLock.acquire();
        try
        {
            return infoSrv.commit(openSearcher);
        }
        finally
        {
            cascadeLock.release();
        }
    }

    private void notifyCommitListeners()
    {
        for (CommitListener listener : commitListeners)
        {
            try
            {
                listener.afterCommit(coreName);
            }
            catch (Throwable e)
            {
                LOGGER.warn("[CORE {}] A commit listener failed", coreName, e);
            }
        }
    }

    protected void doRollback()
    {
        try
        {
            //Acquire the locks for the content tracker and cascade tracker
            contentTracker.getWriteLock().acquire();
            assert(contentTracker.getWriteLock().availablePermits() == 0);

            if (cascadeTracker.isPresent())
            {
                cascadeTracker.get().getWriteLock().acquire();
                assert (cascadeTracker.get().getWriteLock().availablePermits() == 0);
            }

            infoSrv.rollback();

            // Log reasons why the rollback is performed
            if (aclTracker.getRollbackCausedBy() != null)
            {
                LOGGER.warn("Rollback performed due to ACL Tracker error", aclTracker.getRollbackCausedBy());
            }
            if (metadataTracker.getRollbackCausedBy() != null)
            {
                LOGGER.warn("Rollback performed due to Metadata Tracker error", metadataTracker.getRollbackCausedBy());
            }

        }
        catch (Exception e)
        {
            LOGGER.error("Rollback failed", e);
        }
        finally
        {
            //Reset acl Tracker
            aclTracker.setRollback(false, null);
            aclTracker.invalidateState();

            //Reset metadataTracker
            metadataTracker.setRollback(false, null);
            metadataTracker.invalidateState();

            //Reset contentTracker
            contentTracker.setRollback(false, null);
            contentTracker.invalidateState();

            //Reset cascadeTracker
            cascadeTracker.ifPresent(c -> c.setRollback(false, null));
            cascadeTracker.ifPresent(CascadeTracker::invalidateState);

            //Release the locks
            contentTracker.getWriteLock().release();
            cascadeTracker.ifPresent(c -> c.getWriteLock().release());

            rollbackCount.incrementAndGet();
        }
    }

}
