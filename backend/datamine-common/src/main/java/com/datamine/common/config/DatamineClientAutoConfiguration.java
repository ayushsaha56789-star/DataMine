package com.datamine.common.config;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditRecorder;
import com.datamine.common.audit.RemoteAuditRecorder;
import com.datamine.common.client.ConnectionDirectory;
import com.datamine.common.client.ServiceClients;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

/** Service-to-service clients (Eureka + token relay + internal key), connection credentials and the audit client. */
@AutoConfiguration
@EnableConfigurationProperties(DatamineProperties.class)
public class DatamineClientAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ServiceClients serviceClients(
            ObjectProvider<RestClient.Builder> builder,
            ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer,
            DatamineProperties properties) {
        return new ServiceClients(
                builder.getIfAvailable(RestClient::builder),
                loadBalancer.getIfAvailable(),
                properties.getSecurity().getInternalKey());
    }

    /** Used unless the service stores audit events itself (auth-service). */
    @Bean
    @ConditionalOnMissingBean(AuditRecorder.class)
    public AuditRecorder remoteAuditRecorder(ServiceClients clients, DatamineProperties properties) {
        if (!properties.getAudit().isEnabled()) {
            return entry -> LoggerFactory.getLogger("audit").info("{}", entry);
        }
        return new RemoteAuditRecorder(clients.forService(properties.getAudit().getServiceId()));
    }

    @Bean
    @ConditionalOnMissingBean
    public ConnectionDirectory connectionDirectory(ServiceClients clients, DatamineProperties properties) {
        DatamineProperties.Connections c = properties.getConnections();
        return new ConnectionDirectory(clients, c.getServiceId(), c.getServiceUrl());
    }

    @Bean
    @ConditionalOnMissingBean
    public AuditLogger auditLogger(
            AuditRecorder recorder, @Value("${spring.application.name:unknown}") String applicationName) {
        return new AuditLogger(recorder, applicationName);
    }
}
