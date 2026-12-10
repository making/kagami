package am.ik.kagami.publish.web;

import am.ik.kagami.publish.Gav;
import am.ik.kagami.publish.PublishJob;
import am.ik.kagami.publish.PublishRejectedException;
import am.ik.kagami.publish.PublishService;
import am.ik.kagami.publish.PublishState;
import am.ik.kagami.token.KagamiJwtClaims;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Implements the Sonatype Central Portal publisher API as accepted by
 * {@code central-publishing-maven-plugin}.
 * <p>
 * The plugin builds every URL from {@code centralBaseUrl}, so pointing it at Kagami is
 * the only client-side change. The {@code orgId} and {@code userId} query parameters the
 * plugin appends are accepted and ignored; the upstream credentials stay on the server.
 */
@RestController
@RequestMapping("/api/v1/publisher")
public class PublisherController {

	private final PublishService publishService;

	public PublisherController(PublishService publishService) {
		this.publishService = publishService;
	}

	/**
	 * Accept a deployment bundle.
	 * @param bundle the multipart part named {@code bundle}
	 * @param name the deployment name
	 * @param publishingType the publishing type
	 * @param orgId the organization id sent by the plugin; ignored
	 * @param userId the user id sent by the plugin; ignored
	 * @param authentication the authenticated principal, used for per-token namespaces
	 * @return {@code 201} with the synthetic job id as plain text
	 */
	@PostMapping(value = "/upload", produces = MediaType.TEXT_PLAIN_VALUE)
	public ResponseEntity<String> upload(@RequestParam("bundle") MultipartFile bundle,
			@RequestParam(required = false) @Nullable String name,
			@RequestParam(required = false) @Nullable String publishingType,
			@RequestParam(required = false) @Nullable String orgId,
			@RequestParam(required = false) @Nullable String userId, Authentication authentication) throws IOException {
		try (InputStream inputStream = bundle.getInputStream()) {
			PublishJob job = this.publishService.accept(inputStream, name, publishingType,
					tokenNamespaces(authentication));
			return ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.TEXT_PLAIN).body(job.id());
		}
	}

	/**
	 * The group ID prefixes granted to a JWT token. An empty list means the token has no
	 * per-token namespace restriction.
	 */
	private static List<String> tokenNamespaces(Authentication authentication) {
		if (authentication instanceof JwtAuthenticationToken jwt) {
			List<String> namespaces = jwt.getToken().getClaimAsStringList(KagamiJwtClaims.NAMESPACES);
			return namespaces == null ? List.of() : namespaces;
		}
		return List.of();
	}

	/**
	 * Report the deployment status.
	 * @param id the synthetic job id
	 * @return the status in the upstream shape
	 */
	@PostMapping("/status")
	public DeploymentStatusResponse status(@RequestParam String id) {
		PublishJob job = this.publishService.job(id);
		return DeploymentStatusResponse.from(job);
	}

	/**
	 * Report whether a coordinate has been published.
	 * @param namespace the group ID
	 * @param name the artifact ID
	 * @param version the version
	 * @param orgId the organization id sent by the plugin; ignored
	 * @param userId the user id sent by the plugin; ignored
	 * @return {@code {"published": true|false}}
	 */
	@GetMapping("/published")
	public PublishedResponse published(@RequestParam String namespace, @RequestParam String name,
			@RequestParam String version, @RequestParam(required = false) @Nullable String orgId,
			@RequestParam(required = false) @Nullable String userId) {
		Gav gav = Gav.builder().groupId(namespace).artifactId(name).version(version).build();
		return new PublishedResponse(this.publishService.isPublished(gav));
	}

	/**
	 * Publish a validated deployment.
	 * @param id the synthetic job id
	 * @return {@code 204}
	 */
	@PostMapping("/deployment/{id}")
	public ResponseEntity<Void> publish(@PathVariable String id) {
		this.publishService.publish(id);
		return ResponseEntity.noContent().build();
	}

	/**
	 * Delete an unpublished deployment.
	 * @param id the synthetic job id
	 * @return {@code 204}
	 */
	@DeleteMapping("/deployment/{id}")
	public ResponseEntity<Void> delete(@PathVariable String id) {
		this.publishService.delete(id);
		return ResponseEntity.noContent().build();
	}

	@ExceptionHandler(PublishRejectedException.class)
	ResponseEntity<String> rejected(PublishRejectedException e) {
		return ResponseEntity.status(e.status()).contentType(MediaType.TEXT_PLAIN).body(e.getMessage());
	}

	/**
	 * The upstream-compatible deployment status body.
	 *
	 * @param deploymentId the deployment id
	 * @param deploymentName the deployment name
	 * @param deploymentState the upstream state name
	 * @param purls the package URLs
	 * @param errors the errors by category
	 * @param warnings the warnings
	 */
	public record DeploymentStatusResponse(String deploymentId, String deploymentName, String deploymentState,
			List<String> purls, Map<String, List<String>> errors, List<String> warnings) {

		static DeploymentStatusResponse from(PublishJob job) {
			Map<String, List<String>> errors = switch (job.state()) {
				case SUPERSEDED -> Map.of("superseded",
						List.of(job.lastError() == null ? "Superseded by a newer deployment" : job.lastError()));
				case FAILED ->
					Map.of("error", List.of(job.lastError() == null ? "Publishing failed" : job.lastError()));
				default -> Map.of();
			};
			return new DeploymentStatusResponse(job.id(), job.name(), job.state().deploymentState(),
					job.gavs().stream().map(Gav::purl).sorted().toList(), errors, List.of());
		}

	}

	/**
	 * The response of the published endpoint.
	 *
	 * @param published whether the coordinate is published
	 */
	public record PublishedResponse(boolean published) {
	}

}
