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
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * The audit consumer group's committed lag: how many events the topic holds that the
 * group has not committed yet. Reads the offsets through a long lived {@link Admin}
 * client, so a health probe opens no connection of its own.
 */
public class AuditConsumerLag implements Supplier<Long>
{
    static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final Admin admin;
    private final String topic;
    private final String groupId;

    /**
     * @param admin   the Kafka admin client reading the offsets
     * @param topic   the audit topic
     * @param groupId the consumer group whose committed offsets are read
     */
    public AuditConsumerLag(Admin admin, String topic, String groupId)
    {
        this.admin = admin;
        this.topic = topic;
        this.groupId = groupId;
    }

    /** @return the number of events published but not yet committed by the group */
    @Override
    public Long get()
    {
        TopicDescription description = await(admin.describeTopics(List.of(topic)).allTopicNames()).get(topic);
        if (description == null || description.partitions().isEmpty())
        {
            throw new IllegalStateException("topic " + topic + " has no partition");
        }

        Set<TopicPartition> partitions = description.partitions().stream()
                .map(partition -> new TopicPartition(topic, partition.partition()))
                .collect(Collectors.toSet());

        Map<TopicPartition, ListOffsetsResultInfo> ends = offsets(partitions, OffsetSpec.latest());
        Map<TopicPartition, ListOffsetsResultInfo> beginnings = offsets(partitions, OffsetSpec.earliest());
        Map<TopicPartition, OffsetAndMetadata> committed =
                await(admin.listConsumerGroupOffsets(groupId).partitionsToOffsetAndMetadata());

        long lag = 0;
        for (TopicPartition partition : partitions)
        {
            ListOffsetsResultInfo end = ends.get(partition);
            if (end == null)
            {
                throw new IllegalStateException("no end offset for " + partition);
            }
            OffsetAndMetadata offset = committed.get(partition);
            ListOffsetsResultInfo beginning = beginnings.get(partition);
            long from = offset != null ? offset.offset() : beginning != null ? beginning.offset() : 0L;
            lag += Math.max(0L, end.offset() - from);
        }
        return lag;
    }

    private Map<TopicPartition, ListOffsetsResultInfo> offsets(Set<TopicPartition> partitions, OffsetSpec spec)
    {
        Map<TopicPartition, OffsetSpec> request = partitions.stream()
                .collect(Collectors.toMap(Function.identity(), partition -> spec));
        return await(admin.listOffsets(request).all());
    }

    private static <T> T await(KafkaFuture<T> future)
    {
        try
        {
            return future.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while reading the audit offsets", e);
        }
        catch (ExecutionException e)
        {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException(cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
        }
        catch (TimeoutException e)
        {
            throw new IllegalStateException("no answer from Kafka within " + TIMEOUT.toSeconds() + " s", e);
        }
    }
}
