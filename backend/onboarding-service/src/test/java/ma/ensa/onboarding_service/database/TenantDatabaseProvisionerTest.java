package ma.ensa.onboarding_service.database;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class TenantDatabaseProvisionerTest {
    @Test
    void databaseNameIsDeterministicAndValidAsAnUnquotedIdentifier() {
        var tenant = UUID.fromString("a35ed446-9f7e-4bc8-9fa0-176ee1b6afd0");
        assertThat(TenantDatabaseProvisioner.databaseName(tenant)).isEqualTo("tiko_a35ed4469f7e4bc89fa0176ee1b6afd0");
        assertThat(TenantDatabaseProvisioner.databaseName(new UUID(0, 1))).isNotEqualTo(TenantDatabaseProvisioner.databaseName(tenant));
    }
}
