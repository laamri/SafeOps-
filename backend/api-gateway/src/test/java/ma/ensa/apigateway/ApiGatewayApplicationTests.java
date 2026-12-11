package ma.ensa.apigateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "tiko.context.key=gateway-test-key-0123456789abcdef-xyz")
class ApiGatewayApplicationTests {

    @Test
    void contextLoads() {
    }

}
