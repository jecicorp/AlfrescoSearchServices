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
package org.alfresco.indexing.audit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeTopicsResult;
import org.apache.kafka.clients.admin.ListConsumerGroupOffsetsResult;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class AuditConsumerLagTest
{
    private static final String TOPIC = "audit";
    private static final String GROUP = "audit-indexer";
    private static final TopicPartition P0 = new TopicPartition(TOPIC, 0);
    private static final TopicPartition P1 = new TopicPartition(TOPIC, 1);

    private Admin admin;

    @Before
    public void setUp()
    {
        admin = mock(Admin.class);
    }

    private void topic(int partitions)
    {
        List<TopicPartitionInfo> infos = new java.util.ArrayList<>();
        for (int i = 0; i < partitions; i++)
        {
            infos.add(new TopicPartitionInfo(i, null, List.of(), List.of()));
        }
        topicFuture(KafkaFuture.completedFuture(Map.of(TOPIC, new TopicDescription(TOPIC, false, infos))));
    }

    private void topicFuture(KafkaFuture<Map<String, TopicDescription>> future)
    {
        DescribeTopicsResult result = mock(DescribeTopicsResult.class);
        when(result.allTopicNames()).thenReturn(future);
        when(admin.describeTopics(anyCollection())).thenReturn(result);
    }

    private void offsets(Map<TopicPartition, Long> ends, Map<TopicPartition, Long> beginnings,
            Map<TopicPartition, OffsetAndMetadata> committed)
    {
        listOffsets(spec -> spec instanceof OffsetSpec.LatestSpec, ends);
        listOffsets(spec -> spec instanceof OffsetSpec.EarliestSpec, beginnings);
        ListConsumerGroupOffsetsResult groupOffsets = mock(ListConsumerGroupOffsetsResult.class);
        when(groupOffsets.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(committed));
        when(admin.listConsumerGroupOffsets(GROUP)).thenReturn(groupOffsets);
    }

    private void listOffsets(Predicate<OffsetSpec> kind, Map<TopicPartition, Long> values)
    {
        Map<TopicPartition, ListOffsetsResultInfo> infos = new java.util.HashMap<>();
        values.forEach((partition, offset) -> infos.put(partition, new ListOffsetsResultInfo(offset, -1L, Optional.empty())));
        ListOffsetsResult result = mock(ListOffsetsResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(infos));
        when(admin.listOffsets(argThat(request -> request != null && !request.isEmpty()
                && request.values().stream().allMatch(kind)))).thenReturn(result);
    }

    private long lag()
    {
        return new AuditConsumerLag(admin, TOPIC, GROUP).get();
    }

    @Test
    public void sumsTheLagOfEveryPartition()
    {
        topic(2);
        offsets(Map.of(P0, 100L, P1, 50L), Map.of(P0, 0L, P1, 0L),
                Map.of(P0, new OffsetAndMetadata(90L), P1, new OffsetAndMetadata(20L)));

        assertEquals(40L, lag());
    }

    @Test
    public void countsAnUncommittedPartitionFromItsBeginningOffset()
    {
        topic(2);
        offsets(Map.of(P0, 100L, P1, 50L), Map.of(P0, 0L, P1, 30L),
                Map.of(P0, new OffsetAndMetadata(90L)));

        assertEquals(30L, lag());
    }

    @Test
    public void clampsAPartitionWhoseCommittedOffsetExceedsItsEnd()
    {
        topic(2);
        offsets(Map.of(P0, 10L, P1, 50L), Map.of(P0, 0L, P1, 0L),
                Map.of(P0, new OffsetAndMetadata(90L), P1, new OffsetAndMetadata(20L)));

        assertEquals(30L, lag());
    }

    @Test(expected = IllegalStateException.class)
    public void raisesWhenAPartitionHasNoEndOffset()
    {
        topic(2);
        offsets(Map.of(P1, 50L), Map.of(P0, 0L, P1, 0L),
                Map.of(P0, new OffsetAndMetadata(90L), P1, new OffsetAndMetadata(20L)));

        lag();
    }

    @Test
    public void namesTheCauseWhenTheBrokerDoesNotKnowTheTopic()
    {
        KafkaFutureImpl<Map<String, TopicDescription>> failed = new KafkaFutureImpl<>();
        failed.completeExceptionally(new UnknownTopicOrPartitionException("unknown topic audit"));
        topicFuture(failed);

        try
        {
            lag();
            fail("an unknown topic must not report a lag");
        }
        catch (IllegalStateException e)
        {
            assertTrue(e.getMessage(), e.getMessage().startsWith("UnknownTopicOrPartitionException"));
        }
    }

    @Test(expected = IllegalStateException.class)
    public void raisesWhenTheTopicHasNoPartition()
    {
        topic(0);

        lag();
    }
}
