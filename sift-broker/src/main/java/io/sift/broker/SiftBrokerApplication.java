package io.sift.broker;

import io.sift.broker.client.ShardClient;
import io.sift.broker.cluster.ClusterRoutingTable;
import io.sift.broker.service.BrokerScatterGather;
import io.sift.broker.service.BrokerWriteRouter;
import io.sift.broker.service.ClusterControllerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Arrays;
import java.util.List;

@SpringBootApplication
@EnableScheduling
public class SiftBrokerApplication {

    private static final Logger log = LoggerFactory.getLogger(SiftBrokerApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(SiftBrokerApplication.class, args);
    }

    @Bean
    public ClusterRoutingTable clusterRoutingTable(
        @Value("${sift.cluster.shard-count:2}") int shardCount,
        Environment env
    ) {
        ClusterRoutingTable table = new ClusterRoutingTable(shardCount);
        for (int shardId = 0; shardId < shardCount; shardId++) {
            // Supports both sift.broker.routing.<id>=primary[,replica1,...] and SIFT_SHARD_<id>_URLS
            String spec = env.getProperty("sift.broker.routing." + shardId);
            if (spec == null || spec.isBlank()) {
                spec = env.getProperty("SIFT_SHARD_" + shardId + "_URLS");
            }
            if (spec != null && !spec.isBlank()) {
                List<String> urls = Arrays.stream(spec.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
                if (!urls.isEmpty()) {
                    String primary = urls.getFirst();
                    List<String> replicas = urls.size() > 1 ? urls.subList(1, urls.size()) : List.of();
                    table.setRoute(shardId, primary, replicas);
                    log.info("Configured shard {} -> primary={}, replicas={}", shardId, primary, replicas);
                }
            }
        }
        return table;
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

    @Bean
    public ClusterControllerService clusterControllerService(ClusterRoutingTable routingTable, ShardClient shardClient) {
        return new ClusterControllerService(routingTable, shardClient);
    }

    @Bean
    public HealthCheckScheduler healthCheckScheduler(
        ClusterControllerService controller,
        @Value("${sift.cluster.health-check.enabled:true}") boolean enabled
    ) {
        return new HealthCheckScheduler(controller, enabled);
    }

    public static final class HealthCheckScheduler {
        private final ClusterControllerService controller;
        private final boolean enabled;

        public HealthCheckScheduler(ClusterControllerService controller, boolean enabled) {
            this.controller = controller;
            this.enabled = enabled;
        }

        @Scheduled(fixedDelayString = "${sift.cluster.health-check.interval-ms:1000}")
        public void poll() {
            if (enabled) {
                controller.checkClusterHealth();
            }
        }
    }
}
