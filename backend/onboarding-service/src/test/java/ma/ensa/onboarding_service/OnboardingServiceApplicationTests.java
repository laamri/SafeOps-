package ma.ensa.onboarding_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "tiko.context.key=local-onboarding-test-key-32-characters")
class OnboardingServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
