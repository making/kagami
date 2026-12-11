package am.ik.kagami.publish.web;

import am.ik.kagami.KagamiProperties;
import am.ik.kagami.KagamiProperties.Publish;
import am.ik.kagami.KagamiProperties.PublishTarget;
import am.ik.kagami.publish.PublishNamespaces;
import am.ik.kagami.publish.PublishRejectedException;
import am.ik.kagami.publish.SnapshotPassthroughStats;
import am.ik.kagami.publish.SnapshotPath;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriUtils;

/**
 * A transparent passthrough to an upstream Maven SNAPSHOT repository.
 * <p>
 * {@code central-publishing-maven-plugin} deploys SNAPSHOT versions with a plain Maven
 * deploy (HTTP {@code PUT} of artifacts, metadata and checksums) to
 * {@code centralSnapshotsUrl} instead of uploading a bundle. Pointing that URL at Kagami
 * makes the plugin authenticate with its Kagami token while Kagami forwards the request
 * to the target's upstream snapshot repository with the server-side Central credentials.
 * <p>
 * Requests and responses are streamed; artifacts are never stored locally.
 */
@RestController
public class SnapshotPublisherController {

	private static final String SNAPSHOT_PREFIX = "/api/v1/publisher/snapshots/";

	private static final String SNAPSHOT_PATH = "/api/v1/publisher/snapshots";

	/** Maven Resolver probes this optional prefixes index when reading metadata. */
	private static final String PREFIXES_METADATA = ".meta/prefixes.txt";

	/**
	 * Response headers forwarded from the upstream. Everything else, including
	 * {@code Set-Cookie} and hop-by-hop headers, is dropped.
	 */
	private static final Set<String> FORWARDED_RESPONSE_HEADERS = Set.of(HttpHeaders.CONTENT_TYPE,
			HttpHeaders.CONTENT_LENGTH, HttpHeaders.CONTENT_ENCODING, HttpHeaders.ETAG, HttpHeaders.LAST_MODIFIED);

	private final KagamiProperties properties;

	private final SnapshotPassthroughStats stats;

	private final RestClient restClient;

	public SnapshotPublisherController(KagamiProperties properties, SnapshotPassthroughStats stats,
			RestClient.Builder restClientBuilder) {
		this.properties = properties;
		this.stats = stats;
		this.restClient = restClientBuilder.build();
	}

	/**
	 * Forward a repository request to the upstream snapshot repository.
	 * @param request the incoming request
	 * @param response the response to write the upstream result to
	 * @param authentication the authenticated principal, used for per-token namespaces
	 * @throws IOException if writing the response fails
	 */
	@RequestMapping(value = { SNAPSHOT_PATH, SNAPSHOT_PATH + "/**" },
			method = { RequestMethod.GET, RequestMethod.HEAD, RequestMethod.PUT })
	public void forward(HttpServletRequest request, HttpServletResponse response, Authentication authentication)
			throws IOException {
		PublishTarget target = target();
		String requestUri = request.getRequestURI();
		String contextPath = request.getContextPath();
		if (contextPath != null && !contextPath.isEmpty() && requestUri.startsWith(contextPath)) {
			requestUri = requestUri.substring(contextPath.length());
		}
		String repositoryPath = decodePath(requestUri);
		if (PREFIXES_METADATA.equals(repositoryPath)) {
			// Maven Resolver probes the optional prefixes index when it reads metadata.
			// Answer 404 locally: the index only maps group prefixes to repositories,
			// which a single upstream does not need, and Resolver treats 404 as "absent"
			// without a warning. Forwarding the probe instead surfaced Central's 403.
			if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())) {
				throw new PublishRejectedException(HttpStatus.METHOD_NOT_ALLOWED, "The prefixes index is read-only");
			}
			response.setStatus(HttpStatus.NOT_FOUND.value());
			return;
		}
		SnapshotPath path = SnapshotPath.parse(repositoryPath);
		PublishNamespaces.of(target, PublishNamespaces.tokenNamespaces(authentication)).validate(path.groupId());
		forward(request, response, target, repositoryPath);
	}

	private void forward(HttpServletRequest request, HttpServletResponse response, PublishTarget target,
			String repositoryPath) throws IOException {
		HttpMethod method = HttpMethod.valueOf(request.getMethod());
		boolean writeResponseBody = method != HttpMethod.HEAD;
		URI uri = upstreamUri(target, repositoryPath);
		try {
			RestClient.RequestBodySpec spec = this.restClient.method(method).uri(uri).headers(headers -> {
				headers.set(HttpHeaders.AUTHORIZATION, basicAuthorization(target));
				String contentType = request.getContentType();
				if (contentType != null) {
					headers.set(HttpHeaders.CONTENT_TYPE, contentType);
				}
				long contentLength = request.getContentLengthLong();
				if (contentLength >= 0) {
					headers.setContentLength(contentLength);
				}
			});
			if (method == HttpMethod.PUT) {
				spec.body(outputStream -> {
					try (InputStream body = request.getInputStream()) {
						body.transferTo(outputStream);
					}
				});
			}
			spec.exchange((upstreamRequest, upstreamResponse) -> {
				if (method == HttpMethod.PUT) {
					recordUploadOutcome(upstreamResponse.getStatusCode().value());
				}
				response.setStatus(upstreamResponse.getStatusCode().value());
				copyResponseHeaders(upstreamResponse.getHeaders(), response);
				try (InputStream body = upstreamResponse.getBody()) {
					if (writeResponseBody) {
						body.transferTo(response.getOutputStream());
					}
				}
				return Boolean.TRUE;
			});
		}
		catch (ResourceAccessException e) {
			if (method == HttpMethod.PUT) {
				this.stats.recordFailure();
			}
			throw new PublishRejectedException(HttpStatus.BAD_GATEWAY,
					"Failed to reach the upstream snapshot repository");
		}
	}

	private void recordUploadOutcome(int status) {
		if (status >= 200 && status < 300) {
			this.stats.recordUpload();
		}
		else {
			this.stats.recordFailure();
		}
	}

	private PublishTarget target() {
		Publish publish = this.properties.publish();
		if (!publish.enabled()) {
			throw new PublishRejectedException(HttpStatus.NOT_FOUND, "The publisher proxy is not configured");
		}
		return publish.targets().values().iterator().next();
	}

	private static String decodePath(String requestUri) {
		String path;
		if (SNAPSHOT_PATH.equals(requestUri)) {
			path = "";
		}
		else if (requestUri.startsWith(SNAPSHOT_PREFIX)) {
			path = requestUri.substring(SNAPSHOT_PREFIX.length());
		}
		else {
			throw new PublishRejectedException(HttpStatus.BAD_REQUEST, "Invalid snapshot repository path");
		}
		try {
			return UriUtils.decode(path, StandardCharsets.UTF_8);
		}
		catch (IllegalArgumentException e) {
			throw new PublishRejectedException(HttpStatus.BAD_REQUEST, "Invalid snapshot repository path");
		}
	}

	private static URI upstreamUri(PublishTarget target, String repositoryPath) {
		String base = target.snapshotsUrl();
		String normalizedBase = base.endsWith("/") ? base : base + "/";
		// Re-encode the decoded path so that a doubly encoded traversal cannot reach the
		// upstream
		String encoded = UriUtils.encodePath(repositoryPath, StandardCharsets.UTF_8);
		return URI.create(normalizedBase + encoded);
	}

	private static String basicAuthorization(PublishTarget target) {
		String credentials = target.username() + ":" + target.token();
		return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
	}

	private static void copyResponseHeaders(HttpHeaders upstream, HttpServletResponse response) {
		for (String name : FORWARDED_RESPONSE_HEADERS) {
			String value = upstream.getFirst(name);
			if (StringUtils.hasText(value)) {
				response.setHeader(name, value);
			}
		}
	}

	@ExceptionHandler(PublishRejectedException.class)
	ResponseEntity<String> rejected(PublishRejectedException e) {
		return ResponseEntity.status(e.status()).contentType(MediaType.TEXT_PLAIN).body(e.getMessage());
	}

}
