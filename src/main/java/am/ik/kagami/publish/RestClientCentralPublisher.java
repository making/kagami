package am.ik.kagami.publish;

import am.ik.kagami.KagamiProperties.PublishTarget;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * A {@link CentralPublisher} that talks to the Sonatype Central Portal publisher API.
 * <p>
 * The client authenticates with the server-side user token; the token never leaves
 * Kagami. A new client is built for every target because the base URL and the credentials
 * are per target.
 */
@Component
public class RestClientCentralPublisher {

	private static final int MAX_ERROR_BODY_LENGTH = 500;

	private final RestClient.Builder restClientBuilder;

	public RestClientCentralPublisher(RestClient.Builder restClientBuilder) {
		this.restClientBuilder = restClientBuilder;
	}

	/**
	 * Build a publisher for the given target.
	 * @param target the publish target
	 * @return the publisher
	 */
	public CentralPublisher create(PublishTarget target) {
		String credentials = target.username() + ":" + target.token();
		String authorization = "UserToken "
				+ Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
		RestClient client = this.restClientBuilder.clone()
			.baseUrl(target.baseUrl())
			.defaultHeader(HttpHeaders.AUTHORIZATION, authorization)
			.build();
		return new Client(client);
	}

	private static final class Client implements CentralPublisher {

		private final RestClient client;

		private Client(RestClient client) {
			this.client = client;
		}

		@Override
		public String upload(Resource bundle, String name, String publishingType) {
			MultipartBodyBuilder body = new MultipartBodyBuilder();
			body.part("bundle", bundle).filename("central-bundle.zip");
			String deploymentId = call(() -> this.client.post()
				.uri(uriBuilder -> uriBuilder.path("/api/v1/publisher/upload")
					.queryParam("name", name)
					.queryParam("publishingType", publishingType)
					.build())
				.contentType(MediaType.MULTIPART_FORM_DATA)
				.body(body.build())
				.retrieve()
				.body(String.class));
			if (!StringUtils.hasText(deploymentId)) {
				throw new CentralPublishException("Upload returned no deployment id", true, -1, null, null);
			}
			return deploymentId.trim();
		}

		@Override
		public CentralDeploymentStatus status(String deploymentId) {
			CentralDeploymentStatus status = call(() -> this.client.post()
				.uri(uriBuilder -> uriBuilder.path("/api/v1/publisher/status").queryParam("id", deploymentId).build())
				.retrieve()
				.body(CentralDeploymentStatus.class));
			if (status == null) {
				throw new CentralPublishException("Status returned no body", true, -1, null, null);
			}
			return status;
		}

		@Override
		public void publish(String deploymentId) {
			call(() -> this.client.post()
				.uri(uriBuilder -> uriBuilder.path("/api/v1/publisher/deployment/{id}").build(deploymentId))
				.retrieve()
				.toBodilessEntity());
		}

		@Override
		public void delete(String deploymentId) {
			call(() -> this.client.delete()
				.uri(uriBuilder -> uriBuilder.path("/api/v1/publisher/deployment/{id}").build(deploymentId))
				.retrieve()
				.toBodilessEntity());
		}

		@Override
		public boolean published(Gav gav) {
			PublishedResponse response = call(() -> this.client.get()
				.uri(uriBuilder -> uriBuilder.path("/api/v1/publisher/published")
					.queryParam("namespace", gav.groupId())
					.queryParam("name", gav.artifactId())
					.queryParam("version", gav.version())
					.build())
				.retrieve()
				.body(PublishedResponse.class));
			return response != null && response.published();
		}

		private record PublishedResponse(boolean published) {
		}

		private static <T> T call(Supplier<T> supplier) {
			try {
				return supplier.get();
			}
			catch (RestClientResponseException e) {
				throw translate(e);
			}
			catch (ResourceAccessException e) {
				throw new CentralPublishException("Upstream I/O error: " + e.getMessage(), true, -1, null, e);
			}
			catch (RestClientException e) {
				throw new CentralPublishException("Upstream call failed: " + e.getMessage(), false, -1, null, e);
			}
		}

		private static CentralPublishException translate(RestClientResponseException e) {
			int status = e.getStatusCode().value();
			boolean retryable = status == 429 || status == 503;
			String body = e.getResponseBodyAsString();
			if (body.length() > MAX_ERROR_BODY_LENGTH) {
				body = body.substring(0, MAX_ERROR_BODY_LENGTH);
			}
			String message = "Upstream returned %d: %s".formatted(status, body);
			return new CentralPublishException(message, retryable, status, retryAfter(e), e);
		}

		private static @Nullable Duration retryAfter(RestClientResponseException e) {
			HttpHeaders headers = e.getResponseHeaders();
			if (headers == null) {
				return null;
			}
			String value = headers.getFirst(HttpHeaders.RETRY_AFTER);
			if (value == null) {
				return null;
			}
			try {
				return Duration.ofSeconds(Long.parseLong(value.trim()));
			}
			catch (NumberFormatException ignored) {
				return null;
			}
		}

	}

}
