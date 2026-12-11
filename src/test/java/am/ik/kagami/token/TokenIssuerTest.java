package am.ik.kagami.token;

import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Set;

import am.ik.kagami.KagamiProperties;
import am.ik.kagami.token.TokenIssuer.TokenRequest;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenIssuerTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withPropertyValues("kagami.jwt.private-key=classpath:kagami-private.pem",
				"kagami.jwt.public-key=classpath:kagami-public.pem")
		.withUserConfiguration(Config.class)
		.withBean(TokenSigner.class)
		.withBean(InstantSource.class, InstantSource::system)
		.withBean(TokenIssuer.class);

	@Test
	void maxValidityComesFromConfiguration() {
		this.runner.withPropertyValues("kagami.token.max-validity=48h").run(context -> {
			TokenIssuer issuer = context.getBean(TokenIssuer.class);
			assertThat(issuer.maxValidity()).isEqualTo(Duration.ofHours(48));
			assertThat(issuer.issue(request(Duration.ofHours(48)))).isNotBlank();
			assertThatThrownBy(() -> issuer.issue(request(Duration.ofHours(49))))
				.isInstanceOf(IllegalArgumentException.class);
		});
	}

	@Test
	void maxValidityDefaultsToTenYears() {
		this.runner.run(context -> assertThat(context.getBean(TokenIssuer.class).maxValidity())
			.isEqualTo(Duration.ofDays(3650)));
	}

	static TokenRequest request(Duration validity) {
		return TokenRequest.builder()
			.issuer("https://kagami.example.com")
			.validity(validity)
			.repositories(List.of("central"))
			.scope(Set.of("artifacts:read"))
			.userName("test-user")
			.build();
	}

	@TestConfiguration
	@EnableConfigurationProperties(KagamiProperties.class)
	static class Config {

	}

}
