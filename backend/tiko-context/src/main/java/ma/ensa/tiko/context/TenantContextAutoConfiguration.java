package ma.ensa.tiko.context;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Plugged into every service that has this library on its classpath:
 * <ul>
 *     <li>tiko.context.key (required, 32+ characters): the HMAC key shared with the gateway;</li>
 *     <li>tiko.context.public-paths: paths served without a caller (default none);</li>
 *     <li>tiko.context.service-paths: backend-to-backend paths (SERVICE callers only);</li>
 *     <li>tiko.context.write-exempt-paths: writes allowed whatever the organization status;</li>
 *     <li>every DataSource bean is wrapped in {@link TenantDataSource}.</li>
 * </ul>
 */
@AutoConfiguration
public class TenantContextAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    ContextSigner contextSigner(@Value("${tiko.context.key:}") String key,
                                @Value("${tiko.context.max-age:30s}") Duration maxAge) {
        return new ContextSigner(key, Clock.systemUTC(), maxAge);
    }

    /** Off in the api-gateway (tiko.context.filter-enabled=false): it signs contexts, it does not receive them. */
    @Bean
    @ConditionalOnClass(name = "org.springframework.web.servlet.DispatcherServlet")
    @ConditionalOnProperty(name = "tiko.context.filter-enabled", havingValue = "true", matchIfMissing = true)
    FilterRegistrationBean<TenantContextFilter> tenantContextFilter(ContextSigner signer,
            @Value("${tiko.context.public-paths:}") List<String> publicPaths,
            @Value("${tiko.context.write-exempt-paths:}") List<String> writeExemptPaths,
            @Value("${tiko.context.service-paths:/internal/**}") List<String> servicePaths) {
        FilterRegistrationBean<TenantContextFilter> registration = new FilterRegistrationBean<>(
                new TenantContextFilter(signer, clean(publicPaths), clean(writeExemptPaths), clean(servicePaths)));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }

    private static List<String> clean(List<String> paths) {
        return paths.stream().map(String::trim).filter(p -> !p.isEmpty()).toList();
    }

    /** Every DataSource goes through the tenant hook: there is no other way to the database. */
    @Bean
    @ConditionalOnClass(name = "org.springframework.jdbc.datasource.DelegatingDataSource")
    static BeanPostProcessor tenantDataSourceWrapper() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource dataSource && !(bean instanceof TenantDataSource)) {
                    return new TenantDataSource(dataSource);
                }
                return bean;
            }
        };
    }

    @Bean
    @ConditionalOnClass(name = "org.springframework.jdbc.datasource.DelegatingDataSource")
    @ConditionalOnMissingBean
    TenantDatabase tenantDatabase(DataSource dataSource) {
        return new TenantDatabase(dataSource);
    }

    /**
     * The REAL organization status, asked from platform-service (tiko.platform.url) when a ticket or
     * an appointment is created. Absent when no platform URL is configured.
     */
    @Bean
    @ConditionalOnProperty(name = "tiko.platform.url")
    @ConditionalOnMissingBean(OrganizationStanding.Source.class)
    OrganizationStanding.Source organizationStandingSource(ContextSigner signer, @Value("${tiko.platform.url}") String platformUrl,
                                                          @Value("${spring.application.name:service}") String serviceName) {
        return new HttpOrganizationStandingSource(signer, platformUrl, serviceName);
    }

    /** E-mails on behalf of an organization, through the platform's outbox (tiko.platform.url). */
    @Bean
    @ConditionalOnProperty(name = "tiko.platform.url")
    @ConditionalOnMissingBean(OrganizationEmails.class)
    OrganizationEmails organizationEmails(ContextSigner signer, @Value("${tiko.platform.url}") String platformUrl,
                                          @Value("${spring.application.name:service}") String serviceName) {
        return new HttpOrganizationEmails(signer, platformUrl, serviceName);
    }

    /** What a customer may see of a site (public pages), asked from platform-service. */
    @Bean
    @ConditionalOnProperty(name = "tiko.platform.url")
    @ConditionalOnMissingBean(PublicSiteCard.Source.class)
    PublicSiteCard.Source publicSiteCards(ContextSigner signer, @Value("${tiko.platform.url}") String platformUrl,
                                          @Value("${spring.application.name:service}") String serviceName) {
        return new HttpPublicSiteCards(signer, platformUrl, serviceName);
    }

    /** Rate limits of the public endpoints (in memory, per instance). */
    @Bean
    @ConditionalOnMissingBean
    RateLimiter publicRateLimiter() {
        return new RateLimiter(java.time.Clock.systemUTC());
    }

    /** The shared module check on every endpoint annotated with {@link Module}. */
    @Bean
    @ConditionalOnClass(name = "org.springframework.web.servlet.DispatcherServlet")
    @ConditionalOnProperty(name = "tiko.context.filter-enabled", havingValue = "true", matchIfMissing = true)
    org.springframework.web.servlet.config.annotation.WebMvcConfigurer moduleInterceptorConfigurer() {
        return new org.springframework.web.servlet.config.annotation.WebMvcConfigurer() {
            @Override
            public void addInterceptors(org.springframework.web.servlet.config.annotation.InterceptorRegistry registry) {
                registry.addInterceptor(new ModuleInterceptor());
            }
        };
    }

    @Bean
    TenantAccessAdvice tenantAccessAdvice() {
        return new TenantAccessAdvice();
    }

    /** {"code": "...", "status": n}, the error shape every Tiko service uses. */
    @RestControllerAdvice
    public static class TenantAccessAdvice {
        @ExceptionHandler(TenantAccessException.class)
        ResponseEntity<Map<String, Object>> refused(TenantAccessException e) {
            return ResponseEntity.status(e.status()).body(Map.of("code", e.code(), "status", e.status()));
        }
    }
}
