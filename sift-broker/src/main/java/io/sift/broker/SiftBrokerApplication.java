package io.sift.broker;

import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.service.BrokerScatterGather;
import io.sift.broker.service.BrokerWriteRouter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class SiftBrokerApplication {

    public static void main(String[] args) {
        SpringApplication.run(SiftBrokerApplication.class, args);
    }

    @Bean
    public ClusterRoutingTable clusterRoutingTable(@Value("${sift.cluster.shard-count:4}") int shardCount) {
        return new ClusterRoutingTable(shardCount);
    }

    @Bean
    public ShardClient shardClient() {
        return new ShardClient();
    }

    @Bean
    public BrokerScatterGather brokerScatterGather(ClusterRoutingTable routingTable, ShardClient shardClient) {
        return new BrokerScatterGather(routingTable, shardClient);
    }

    @Bean
    public BrokerWriteRouter brokerWriteRouter(ClusterRoutingTable routingTable, ShardClient shardClient) {
        return new BrokerWriteRouter(routingTable, shardClient);
    }
}
